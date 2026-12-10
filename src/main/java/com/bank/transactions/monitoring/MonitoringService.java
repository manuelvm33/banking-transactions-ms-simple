package com.bank.transactions.monitoring;

import com.bank.transactions.entity.CurrencyCode;
import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.exception.ErrorResponseFactory;
import com.bank.transactions.service.ExchangeRateService;
import com.bank.transactions.service.TransactionMetrics;
import io.micrometer.core.instrument.Timer;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Foto actual del estado de la aplicacion, leida de Micrometer y de los buffers en memoria. */
@Service
@RequiredArgsConstructor
public class MonitoringService {

    public record Summary(Instant timestamp, String application, double uptimeSeconds, Http http,
                          List<EndpointStat> endpoints, Transactions transactions, Exchange exchange, Jvm jvm,
                          Database database, Map<String, Long> errorsByCode, Map<LogStore.LogLevel, Long> logLevels) {
    }

    /**
     * Totales HTTP de la API de negocio desde el arranque (media, maximo, 4xx/5xx) y lo ocurrido en
     * los ultimos {@code percentileWindowSeconds}: percentiles desde los buckets de
     * http.server.requests (misma fuente que el grafico), peticiones ({@code percentileRequests}) y
     * errores de esa ventana. El SLO de disponibilidad mide solo 5xx: {@code windowServerErrors}.
     * Los percentiles estan acotados al maximo observado. Con menos de {@code minSamples} peticiones
     * en la ventana, la tasa y el p95 no son una senal: el dashboard lo muestra como muestra insuficiente.
     */
    public record Http(long totalRequests, long clientErrors, long serverErrors, double avgMs, double maxMs,
                       long percentileWindowSeconds, long percentileRequests, long windowClientErrors,
                       long windowServerErrors, int minSamples, Double p50Ms, Double p95Ms, Double p99Ms) {
    }

    public record EndpointStat(String method, String uri, long count, long errors, double avgMs, double maxMs) {
    }

    /**
     * {@code volumeCopByType}: suma de importes completados por tipo de operacion, en COP.
     * {@code p95ExecutionMs} (null = sin operaciones en la ventana) es de la misma
     * ventana que los percentiles HTTP; {@code avgExecutionMs} es la media desde el arranque.
     *
     * <p>Lo no completado se separa igual que en el SLO: {@code rejected}/{@code rejectionReasons} son
     * rechazos de negocio (4xx, la API respondio bien) y {@code failed}/{@code failureReasons} son
     * fallos del servidor (5xx, p. ej. ACCOUNT_LOCKED), que si cuentan para el SLO. Sale del tag
     * {@code outcome} (rejected | error) que el contador ya tenia.
     */
    public record Transactions(Map<TransactionType, Long> completed, Map<TransactionType, Long> rejected,
                               Map<TransactionType, Long> failed,
                               Map<TransactionType, Double> avgExecutionMs, Map<TransactionType, Double> p95ExecutionMs,
                               Map<TransactionType, Long> windowCount,
                               Map<TransactionType, Double> volumeCopByType, Map<String, Long> rejectionReasons,
                               Map<String, Long> failureReasons) {
    }

    /** Estado del conversor informativo: tasas fijas vigentes y conversiones servidas por divisa. */
    public record Exchange(Map<CurrencyCode, BigDecimal> copPerUnit, Map<CurrencyCode, Long> conversions) {
    }

    /**
     * {@code liveAfterGcMb}: memoria viva tras la ultima recoleccion de la generacion vieja
     * ({@code jvm.gc.live.data.size}). Es lo que de verdad retiene la aplicacion; {@code heapUsedMb}
     * incluye basura aun no recolectada y por eso sube aunque no haya fuga.
     */
    public record Jvm(double heapUsedMb, double heapMaxMb, double liveAfterGcMb, double cpuPercent,
                      double systemCpuPercent, double threads, double gcPauses, double gcPauseTotalMs) {
    }

    /** {@code acquireP95Ms}: p95 de la espera por una conexion libre del pool en la ventana (null si no hubo). */
    public record Database(double active, double idle, double max, double pending, Double acquireP95Ms) {
    }

    private static final double MB = 1_048_576;

    private final MeterReader meters;
    private final MetricsSampler sampler;
    private final LogStore logStore;
    private final ExchangeRateService exchangeRateService;

    @Value("${spring.application.name}")
    private String application;

    public Summary summary() {
        MetricsSampler.WindowStats window = sampler.window(MetricsSampler.PERCENTILE_WINDOW);
        return new Summary(Instant.now(), application, meters.gauge("process.uptime"), http(window), endpoints(),
                transactions(window), exchange(), jvm(), database(window), errorsByCode(), logStore.totalsByLevel());
    }

    private Http http(MetricsSampler.WindowStats window) {
        long count = meters.timerCount(MetricsSampler.HTTP_METRIC);
        double total = meters.timerTotalMs(MetricsSampler.HTTP_METRIC);
        double max = meters.timers(MetricsSampler.HTTP_METRIC).stream()
                .mapToDouble(timer -> sampler.maxMs(MetricsSampler.endpointKey(timer), timer.max(TimeUnit.MILLISECONDS)))
                .max().orElse(0);
        long clientErrors = 0;
        long serverErrors = 0;
        for (Timer timer : meters.timers(MetricsSampler.HTTP_METRIC)) {
            String status = timer.getId().getTag("status");
            if (status != null && status.startsWith("4")) {
                clientErrors += timer.count();
            } else if (status != null && status.startsWith("5")) {
                serverErrors += timer.count();
            }
        }
        return new Http(count, clientErrors, serverErrors, round(count > 0 ? total / count : 0), round(max),
                window.window().toSeconds(), window.requests(), window.clientErrors(), window.serverErrors(),
                MetricsSampler.MIN_SAMPLES, roundOrNull(window.p50Ms()),
                roundOrNull(window.p95Ms()), roundOrNull(window.p99Ms()));
    }

    /** null (sin peticiones en la ventana) en lugar de 0: el dashboard muestra "sin trafico". */
    private static Double roundOrNull(double value) {
        return Double.isNaN(value) ? null : MetricsSampler.round(value);
    }

    private List<EndpointStat> endpoints() {
        Map<String, long[]> counts = new TreeMap<>();
        Map<String, double[]> times = new TreeMap<>();
        for (Timer timer : meters.timers(MetricsSampler.HTTP_METRIC)) {
            String key = MetricsSampler.endpointKey(timer);
            String status = timer.getId().getTag("status");
            long[] c = counts.computeIfAbsent(key, k -> new long[2]);
            c[0] += timer.count();
            if (status != null && (status.startsWith("4") || status.startsWith("5"))) {
                c[1] += timer.count();
            }
            double[] t = times.computeIfAbsent(key, k -> new double[2]);
            t[0] += timer.totalTime(TimeUnit.MILLISECONDS);
            t[1] = Math.max(t[1], sampler.maxMs(key, timer.max(TimeUnit.MILLISECONDS)));
        }
        List<EndpointStat> result = new ArrayList<>();
        counts.forEach((key, c) -> {
            String[] parts = key.split(" ", 2);
            double[] t = times.get(key);
            result.add(new EndpointStat(parts[0], parts[1], c[0], c[1], round(c[0] > 0 ? t[0] / c[0] : 0), round(t[1])));
        });
        result.sort(Comparator.comparingLong(EndpointStat::count).reversed());
        return result;
    }

    private Transactions transactions(MetricsSampler.WindowStats window) {
        Map<TransactionType, Long> completed = new EnumMap<>(TransactionType.class);
        Map<TransactionType, Long> rejected = new EnumMap<>(TransactionType.class);
        Map<TransactionType, Long> failed = new EnumMap<>(TransactionType.class);
        Map<TransactionType, Double> avgMs = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) {
            completed.put(type, (long) meters.counterSum(TransactionMetrics.COUNTER, "type", type.name(), "outcome", "success"));
            rejected.put(type, (long) meters.counterSum(TransactionMetrics.COUNTER, "type", type.name(), "outcome", "rejected"));
            failed.put(type, (long) meters.counterSum(TransactionMetrics.COUNTER, "type", type.name(), "outcome", "error"));
            long count = meters.timerCount(TransactionMetrics.TIMER, "type", type.name());
            avgMs.put(type, round(count > 0 ? meters.timerTotalMs(TransactionMetrics.TIMER, "type", type.name()) / count : 0));
        }
        Map<TransactionType, Double> volume = new EnumMap<>(TransactionType.class);
        for (TransactionType type : TransactionType.values()) {
            volume.put(type, 0.0);
        }
        meters.summaries(TransactionMetrics.AMOUNT).forEach(summary ->
                volume.merge(TransactionType.valueOf(summary.getId().getTag("type")), summary.totalAmount(), Double::sum));
        volume.replaceAll((type, amount) -> round(amount));
        Map<TransactionType, Double> p95 = new EnumMap<>(TransactionType.class);
        window.transactionP95Ms().forEach((type, value) -> p95.put(type, roundOrNull(value)));
        return new Transactions(completed, rejected, failed, avgMs, p95, window.transactionCount(), volume,
                reasonsFor("rejected"), reasonsFor("error"));
    }

    /** Totales por motivo de un {@code outcome} del contador de transacciones (rejected = 4xx, error = 5xx). */
    private Map<String, Long> reasonsFor(String outcome) {
        Map<String, Long> reasons = new TreeMap<>();
        meters.counters(TransactionMetrics.COUNTER).stream()
                .filter(counter -> outcome.equals(counter.getId().getTag("outcome")))
                .forEach(counter -> reasons.merge(counter.getId().getTag("reason"), (long) counter.count(), Long::sum));
        return reasons;
    }

    private Exchange exchange() {
        Map<CurrencyCode, BigDecimal> rates = exchangeRateService.rates();
        Map<CurrencyCode, Long> conversions = new EnumMap<>(CurrencyCode.class);
        rates.keySet().forEach(currency -> conversions.put(currency,
                (long) meters.counterSum(ExchangeRateService.CONVERSIONS_METRIC, "currency", currency.name())));
        return new Exchange(new TreeMap<>(rates), conversions);
    }

    private Jvm jvm() {
        return new Jvm(round(meters.gauge("jvm.memory.used", "area", "heap") / MB),
                round(meters.positiveGaugeSum("jvm.memory.max", "area", "heap") / MB),
                round(meters.gauge("jvm.gc.live.data.size") / MB),
                round(meters.gauge("process.cpu.usage") * 100), round(meters.gauge("system.cpu.usage") * 100),
                meters.gauge("jvm.threads.live"), meters.timerCount("jvm.gc.pause"),
                round(meters.timerTotalMs("jvm.gc.pause")));
    }

    private Database database(MetricsSampler.WindowStats window) {
        return new Database(meters.gauge("hikaricp.connections.active"), meters.gauge("hikaricp.connections.idle"),
                meters.gauge("hikaricp.connections.max"), meters.gauge("hikaricp.connections.pending"),
                roundOrNull(window.dbAcquireP95Ms()));
    }

    private Map<String, Long> errorsByCode() {
        Map<String, Long> errors = new TreeMap<>();
        meters.counters(ErrorResponseFactory.ERRORS_METRIC).forEach(counter ->
                errors.merge(counter.getId().getTag("status") + " " + counter.getId().getTag("code"),
                        (long) counter.count(), Long::sum));
        return errors;
    }

    private static double round(double value) {
        return Double.isNaN(value) ? 0 : MetricsSampler.round(value);
    }
}
