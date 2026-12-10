package com.bank.transactions.monitoring;

import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.service.TransactionMetrics;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Component;

/**
 * Toma una muestra de las metricas cada {@code app.monitoring.sample-interval} y conserva las
 * ultimas {@code max-samples}. Los contadores de Micrometer son acumulados; aqui se convierten
 * en tasas por intervalo (peticiones/s, errores, latencia media del intervalo), que es lo que
 * Grafana calcularia con {@code rate()} sobre Prometheus.
 *
 * <p><b>Percentiles.</b> p95/p99 salen de los buckets del histograma de {@code http.server.requests}
 * (los mismos que {@code http_server_requests_seconds_bucket}): la muestra usa la diferencia entre
 * dos fotos (el intervalo) y la tarjeta del dashboard la diferencia con la foto de hace
 * {@link #PERCENTILE_WINDOW}. Una sola fuente para tarjeta, grafico y Prometheus.
 *
 * <p><b>Maximos.</b> {@code Timer.max()} es un maximo con ventana deslizante (~2 min): pasado ese
 * tiempo vuelve a 0 aunque haya habido peticiones lentas. En cada muestra se guarda el mayor valor
 * visto por endpoint, asi "Max ms" es el maximo desde el arranque, igual que la media.
 */
@Slf4j
@Component
public class MetricsSampler {

    public static final String HTTP_METRIC = "http.server.requests";
    /** Ventana de los percentiles de la tarjeta "Latencia p95". */
    public static final Duration PERCENTILE_WINDOW = Duration.ofMinutes(5);
    /**
     * Peticiones minimas en la ventana para que una tasa o un p95 sean una senal. Con menos de 20
     * muestras el p95 no se distingue del maximo (hace falta al menos 1 de cada 20 por encima) y una
     * tasa de error solo puede valer 0 % o saltos enormes (1 de 1 = 100 %).
     */
    public static final int MIN_SAMPLES = 20;
    /** Timer de HikariCP: tiempo esperando una conexion libre del pool. */
    public static final String DB_ACQUIRE_METRIC = "hikaricp.connections.acquire";

    public record Sample(Instant timestamp, double requestsPerSecond, long requests, long clientErrors,
                         long serverErrors, double avgLatencyMs, double p95LatencyMs, double p99LatencyMs,
                         Map<TransactionType, Long> transactions, long rejectedTransactions,
                         double avgTransactionMs, double heapUsedMb, double cpuPercent, double threads,
                         double dbActiveConnections, long logErrors, long logWarnings) {
    }

    /**
     * Lo ocurrido en los ultimos {@code window} (diferencia entre la foto actual y la de antes del
     * inicio de la ventana). Los percentiles son NaN si no hubo eventos en la ventana.
     *
     * <ul>
     *   <li>HTTP: peticiones, 4xx, 5xx y p50/p95/p99 de {@code http.server.requests}.</li>
     *   <li>{@code transactionP95Ms}: p95 de {@code banking.transaction} por tipo de operacion.</li>
     *   <li>{@code dbAcquire*}: espera para obtener conexion del pool ({@code hikaricp.connections.acquire}).
     *       Si sube, la latencia viene de la saturacion del pool.</li>
     * </ul>
     */
    public record WindowStats(Duration window, long requests, long clientErrors, long serverErrors,
                              double p50Ms, double p95Ms, double p99Ms,
                              Map<TransactionType, Double> transactionP95Ms, Map<TransactionType, Long> transactionCount,
                              double dbAcquireP95Ms, long dbAcquires) {
    }

    private record Totals(Instant at, long requests, long clientErrors, long serverErrors, double latencyTotalMs,
                          LatencyHistogram latency, Map<TransactionType, Long> transactions, long rejected,
                          long txCount, double txTotalMs, long logErrors, long logWarnings,
                          Map<TransactionType, LatencyHistogram> txLatency,
                          LatencyHistogram dbAcquire) {

        /** Linea base cuando aun no hay foto anterior a la ventana: todo desde el arranque. */
        static Totals zero() {
            Map<TransactionType, Long> noTransactions = new EnumMap<>(TransactionType.class);
            Map<TransactionType, LatencyHistogram> noLatency = new EnumMap<>(TransactionType.class);
            for (TransactionType type : TransactionType.values()) {
                noTransactions.put(type, 0L);
                noLatency.put(type, LatencyHistogram.EMPTY);
            }
            return new Totals(Instant.EPOCH, 0, 0, 0, 0, LatencyHistogram.EMPTY, noTransactions, 0, 0, 0, 0, 0,
                    noLatency, LatencyHistogram.EMPTY);
        }
    }

    private final MeterReader meters;
    private final LogStore logStore;
    private final MonitoringProperties properties;
    private final ObjectProvider<TaskScheduler> taskScheduler;
    private final Deque<Sample> samples = new ArrayDeque<>();
    /** Fotos del histograma alineadas con las muestras, para los percentiles por ventana. */
    private final Deque<Totals> history = new ArrayDeque<>();
    private final Map<String, Double> maxByEndpoint = new ConcurrentHashMap<>();
    /** Maximo visto por Timer (banking.transaction:TIPO, hikaricp...), para acotar sus p95. */
    private final Map<String, Double> maxByMetric = new ConcurrentHashMap<>();
    private Totals previous;
    private ScheduledFuture<?> task;

    public MetricsSampler(MeterReader meters, LogStore logStore, MonitoringProperties properties,
                          ObjectProvider<TaskScheduler> taskScheduler) {
        this.meters = meters;
        this.logStore = logStore;
        this.properties = properties;
        this.taskScheduler = taskScheduler;
    }

    /** Tras el arranque completo: antes, las metricas de JVM y del pool aun no estan registradas. */
    @EventListener(ApplicationReadyEvent.class)
    void start() {
        TaskScheduler scheduler = taskScheduler.getIfAvailable();
        if (scheduler == null) {
            log.warn("No TaskScheduler bean available: the dashboard time series will stay empty "
                    + "(is @EnableScheduling missing?)");
            return;
        }
        task = scheduler.scheduleAtFixedRate(this::sampleSafely, properties.sampleInterval());
    }

    @PreDestroy
    void stop() {
        if (task != null) {
            task.cancel(false);
        }
    }

    public List<Sample> samples() {
        synchronized (samples) {
            return new ArrayList<>(samples);
        }
    }

    /**
     * Estadisticas de los ultimos {@code window}: foto actual menos la foto mas reciente tomada
     * antes del inicio de la ventana (o desde el arranque si aun no la hay).
     */
    public WindowStats window(Duration window) {
        Totals now = readTotals();
        Instant from = now.at().minus(window);
        Totals baseline = Totals.zero();
        synchronized (history) {
            for (Totals totals : history) {
                if (totals.at().isAfter(from)) {
                    break;
                }
                baseline = totals;
            }
        }
        LatencyHistogram http = now.latency().minus(baseline.latency());
        Map<TransactionType, Double> txP95 = new EnumMap<>(TransactionType.class);
        Map<TransactionType, Long> txCount = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) {
            LatencyHistogram tx = now.txLatency().get(type).minus(baseline.txLatency().get(type));
            txP95.put(type, capped(tx.quantileMs(0.95),
                    maxSinceStartMs(TransactionMetrics.TIMER + ":" + type, TransactionMetrics.TIMER, "type", type.name())));
            txCount.put(type, tx.count());
        }
        LatencyHistogram acquire = now.dbAcquire().minus(baseline.dbAcquire());
        double httpMax = httpMaxMs();
        return new WindowStats(window, http.count(), now.clientErrors() - baseline.clientErrors(),
                now.serverErrors() - baseline.serverErrors(), capped(http.quantileMs(0.5), httpMax),
                capped(http.quantileMs(0.95), httpMax), capped(http.quantileMs(0.99), httpMax), txP95, txCount,
                capped(acquire.quantileMs(0.95), maxSinceStartMs(DB_ACQUIRE_METRIC, DB_ACQUIRE_METRIC)), acquire.count());
    }

    /** Maximo desde el arranque de un endpoint ("GET /api/..."), combinado con el maximo actual. */
    public double maxMs(String endpointKey, double currentMaxMs) {
        return Math.max(currentMaxMs, maxByEndpoint.getOrDefault(endpointKey, 0.0));
    }

    public static String endpointKey(Timer timer) {
        return timer.getId().getTag("method") + " " + timer.getId().getTag("uri");
    }

    private void sampleSafely() {
        try {
            sample();
        } catch (RuntimeException ex) {
            log.warn("Metrics sampling failed: {}", ex.getMessage());
        }
    }

    synchronized void sample() {
        trackMaxima();
        Totals current = readTotals();
        if (previous != null) {
            Sample sample = toSample(previous, current);
            synchronized (samples) {
                if (samples.size() >= capacity()) {
                    samples.removeFirst();
                }
                samples.addLast(sample);
            }
        }
        synchronized (history) {
            history.addLast(current);
            Instant oldestNeeded = current.at().minus(PERCENTILE_WINDOW).minus(properties.sampleInterval());
            for (Iterator<Totals> it = history.iterator(); it.hasNext() && history.size() > 1; ) {
                Totals totals = it.next();
                // Se conserva una foto anterior al inicio de la ventana: es la linea base.
                if (totals.at().isBefore(oldestNeeded) || history.size() > capacity()) {
                    it.remove();
                } else {
                    break;
                }
            }
        }
        previous = current;
    }

    private int capacity() {
        return Math.max(10, properties.maxSamples());
    }

    private void trackMaxima() {
        for (Timer timer : meters.timers(HTTP_METRIC)) {
            maxByEndpoint.merge(endpointKey(timer), timer.max(TimeUnit.MILLISECONDS), Math::max);
        }
        for (TransactionType type : TransactionType.values()) {
            maxByMetric.merge(TransactionMetrics.TIMER + ":" + type, meters.timerMaxMs(TransactionMetrics.TIMER,
                    "type", type.name()), Math::max);
        }
        maxByMetric.merge(DB_ACQUIRE_METRIC, meters.timerMaxMs(DB_ACQUIRE_METRIC), Math::max);
    }

    /** Maximo desde el arranque de un Timer (todas sus series con esos tags), en ms. */
    private double maxSinceStartMs(String key, String name, String... tags) {
        return Math.max(meters.timerMaxMs(name, tags), maxByMetric.getOrDefault(key, 0.0));
    }

    /** Maximo desde el arranque de toda la API de negocio, en ms. */
    public double httpMaxMs() {
        return meters.timers(HTTP_METRIC).stream()
                .mapToDouble(timer -> maxMs(endpointKey(timer), timer.max(TimeUnit.MILLISECONDS)))
                .max().orElse(0);
    }

    /**
     * Un percentil interpolado desde buckets es una estimacion: con pocas muestras cae cerca del
     * limite superior del bucket y puede superar el valor mas alto observado (una muestra de 939 ms
     * da p95 = 980 ms en el bucket 895-984 ms). Prometheus no lo corrige; aqui se acota al maximo
     * desde el arranque, que siempre es mayor o igual que el percentil real de cualquier ventana.
     */
    public static double capped(double quantileMs, double maxMs) {
        return Double.isNaN(quantileMs) || maxMs <= 0 ? quantileMs : Math.min(quantileMs, maxMs);
    }

    private Totals readTotals() {
        long requests = meters.timerCount(HTTP_METRIC);
        long clientErrors = 0;
        long serverErrors = 0;
        for (var timer : meters.timers(HTTP_METRIC)) {
            String status = timer.getId().getTag("status");
            if (status != null && status.startsWith("4")) {
                clientErrors += timer.count();
            } else if (status != null && status.startsWith("5")) {
                serverErrors += timer.count();
            }
        }
        Map<TransactionType, Long> transactions = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) {
            transactions.put(type, (long) meters.counterSum(TransactionMetrics.COUNTER, "type", type.name(),
                    "outcome", "success"));
        }
        long rejected = (long) (meters.counterSum(TransactionMetrics.COUNTER, "outcome", "rejected")
                + meters.counterSum(TransactionMetrics.COUNTER, "outcome", "error"));
        Map<LogStore.LogLevel, Long> logs = logStore.totalsByLevel();
        Map<TransactionType, LatencyHistogram> txLatency = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) {
            txLatency.put(type, meters.histogram(TransactionMetrics.TIMER, "type", type.name()));
        }
        return new Totals(Instant.now(), requests, clientErrors, serverErrors, meters.timerTotalMs(HTTP_METRIC),
                meters.histogram(HTTP_METRIC), transactions, rejected, meters.timerCount(TransactionMetrics.TIMER),
                meters.timerTotalMs(TransactionMetrics.TIMER),
                logs.get(LogStore.LogLevel.ERROR), logs.get(LogStore.LogLevel.WARN),
                txLatency, meters.histogram(DB_ACQUIRE_METRIC));
    }

    private Sample toSample(Totals before, Totals now) {
        double seconds = Math.max(0.001, (now.at().toEpochMilli() - before.at().toEpochMilli()) / 1000.0);
        long requests = now.requests() - before.requests();
        double avgLatency = requests > 0 ? (now.latencyTotalMs() - before.latencyTotalMs()) / requests : 0;
        LatencyHistogram interval = now.latency().minus(before.latency());
        long txCount = now.txCount() - before.txCount();
        double avgTx = txCount > 0 ? (now.txTotalMs() - before.txTotalMs()) / txCount : 0;
        Map<TransactionType, Long> transactions = new EnumMap<>(TransactionType.class);
        now.transactions().forEach((type, total) -> transactions.put(type, total - before.transactions().get(type)));
        return new Sample(now.at(), round(requests / seconds), requests,
                now.clientErrors() - before.clientErrors(), now.serverErrors() - before.serverErrors(),
                round(avgLatency), round(nanToZero(capped(interval.quantileMs(0.95), httpMaxMs()))),
                round(nanToZero(capped(interval.quantileMs(0.99), httpMaxMs()))),
                transactions, now.rejected() - before.rejected(), round(avgTx),
                round(meters.gauge("jvm.memory.used", "area", "heap") / 1_048_576),
                round(meters.gauge("process.cpu.usage") * 100), meters.gauge("jvm.threads.live"),
                meters.gauge("hikaricp.connections.active"),
                now.logErrors() - before.logErrors(), now.logWarnings() - before.logWarnings());
    }

    private static double nanToZero(double value) {
        return Double.isNaN(value) ? 0 : value;
    }

    static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
