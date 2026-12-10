package com.bank.transactions.observability;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.bank.transactions.monitoring.LatencyHistogram;
import com.bank.transactions.monitoring.LogStore;
import com.bank.transactions.monitoring.MetricsSampler;
import com.bank.transactions.monitoring.MonitoringProperties;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class ObservabilityTest {

    @Test
    void validCorrelationIdIsKept() {
        assertThat(RequestTracingFilter.resolveCorrelationId("order-123_abc.9")).isEqualTo("order-123_abc.9");
    }

    @Test
    void unsafeOrMissingCorrelationIdIsReplaced() {
        // Saltos de linea o caracteres raros permitirian falsificar lineas de log.
        assertThat(RequestTracingFilter.resolveCorrelationId("abc\nFAKE LOG LINE")).hasSize(36);
        assertThat(RequestTracingFilter.resolveCorrelationId("x".repeat(65))).hasSize(36);
        assertThat(RequestTracingFilter.resolveCorrelationId(null)).hasSize(36);
    }

    @Test
    void onlyApiRequestsOutsideMonitoringAreBusinessRequests() {
        assertThat(ObservedPaths.isBusinessRequest("/api/transactions/deposits")).isTrue();
        assertThat(ObservedPaths.isBusinessRequest("/api/monitoring/summary")).isFalse();
        assertThat(ObservedPaths.isBusinessRequest("/actuator/prometheus")).isFalse();
        assertThat(ObservedPaths.isBusinessRequest("/index.html")).isFalse();
    }

    private static final LoggerContext CONTEXT = new LoggerContext();

    private static void append(LogStore store, Level level, String message, long timestamp, Map<String, String> mdc)
            throws Exception {
        Method append = LogStore.class.getDeclaredMethod("append", ch.qos.logback.classic.spi.ILoggingEvent.class);
        append.setAccessible(true);
        LoggingEvent event = new LoggingEvent();
        event.setLoggerName("test.Logger");
        event.setLoggerContext(CONTEXT);
        event.setLevel(level);
        event.setMessage(message);
        event.setTimeStamp(timestamp);
        event.setMDCPropertyMap(mdc);
        append.invoke(store, event);
    }

    private static LogStore.LogQuery query(LogStore.LogLevel level, String text, String traceId, String correlationId,
                                           Duration since) {
        return new LogStore.LogQuery(level, text, traceId, correlationId, since, 100);
    }

    @Test
    void logStoreKeepsErrorsInTheirOwnBoundedBufferAndFiltersServerSide() throws Exception {
        LogStore store = new LogStore(new MonitoringProperties(Duration.ofSeconds(5), 10, 10, 10, 10));
        long now = System.currentTimeMillis();
        for (int i = 0; i < 30; i++) {
            append(store, i % 3 == 0 ? Level.ERROR : Level.INFO, "message " + i, now,
                    Map.of("traceId", "trace-" + i, "correlationId", "cid-" + i));
        }

        LogStore.LogPage all = store.query(LogStore.LogQuery.all(100));
        assertThat(all.matched()).isEqualTo(20);                          // 10 ERROR + las ultimas 10 INFO
        assertThat(all.entries().get(0).message()).isEqualTo("message 29"); // mas reciente primero
        assertThat(all.retention().otherRetained()).isEqualTo(10);        // acotado
        assertThat(all.retention().errorRetained()).isEqualTo(10);

        // Las 20 INFO posteriores no desplazaron el ERROR mas antiguo.
        assertThat(store.query(query(LogStore.LogLevel.ERROR, null, null, null, null)).entries())
                .extracting(LogStore.LogEntry::message).hasSize(10).endsWith("message 0");
        assertThat(store.query(query(null, null, null, "cid-27", null)).entries()).singleElement()
                .extracting(LogStore.LogEntry::traceId).isEqualTo("trace-27");
        assertThat(store.query(query(null, null, "trace-24", null, null)).matched()).isEqualTo(1);
        assertThat(store.query(query(null, "MESSAGE 28", null, null, null)).matched()).isEqualTo(1); // sin mayusculas

        // Ventana de tiempo: una linea de hace 2 h queda fuera de "1h" pero dentro de "all".
        append(store, Level.WARN, "old warning", now - Duration.ofHours(2).toMillis(), Map.of());
        assertThat(store.query(query(LogStore.LogLevel.WARN, "old", null, null, Duration.ofHours(1))).matched()).isZero();
        assertThat(store.query(query(LogStore.LogLevel.WARN, "old", null, null, null)).matched()).isEqualTo(1);
        assertThat(store.totalsByLevel().get(LogStore.LogLevel.ERROR)).isEqualTo(10);
    }

    /** Escenario de B2: 3 errores, luego 5 000 INFO; level=ERROR&since=all debe seguir mostrando los 3. */
    @Test
    void errorsSurviveAFloodOfInfoLines() throws Exception {
        LogStore store = new LogStore(new MonitoringProperties(Duration.ofSeconds(5), 180, 500, 2000, 200));
        long now = System.currentTimeMillis();
        for (int i = 1; i <= 3; i++) {
            append(store, Level.ERROR, "error " + i, now, Map.of("traceId", "t" + i));
        }
        for (int i = 0; i < 5_000; i++) {
            append(store, Level.INFO, "info " + i, now, Map.of());
        }

        LogStore.LogPage errors = store.query(query(LogStore.LogLevel.ERROR, null, null, null, null));
        assertThat(errors.matched()).isEqualTo(3);
        assertThat(errors.entries()).extracting(LogStore.LogEntry::message)
                .containsExactly("error 3", "error 2", "error 1");
        assertThat(store.query(LogStore.LogQuery.all(10)).retention().otherRetained()).isEqualTo(500);
    }

    @Test
    void percentilesAreInterpolatedFromHistogramBucketsLikePrometheus() {
        LatencyHistogram before = new LatencyHistogram(new TreeMap<>(Map.of(10.0, 10.0, 20.0, 10.0, 50.0, 10.0)), 10);
        LatencyHistogram now = new LatencyHistogram(new TreeMap<>(Map.of(10.0, 60.0, 20.0, 100.0, 50.0, 110.0)), 110);

        LatencyHistogram interval = now.minus(before);   // 100 peticiones: 50 <=10ms, 40 en (10,20], 10 en (20,50]
        assertThat(interval.count()).isEqualTo(100);
        assertThat(interval.quantileMs(0.5)).isEqualTo(10.0);
        assertThat(interval.quantileMs(0.95)).isEqualTo(35.0);  // 20 + (50-20) * (95-90)/(100-90)
        assertThat(LatencyHistogram.EMPTY.quantileMs(0.95)).isNaN();
    }

    /**
     * P01: con una sola muestra de 938,89 ms (bucket 894,78-984,26 ms de Micrometer) la interpolacion
     * da p95 = 979,79 y p99 = 983,37, por encima del maximo real. El dashboard los acota al maximo.
     */
    @Test
    void percentileFromFewSamplesIsCappedAtTheObservedMaximum() {
        double lower = 894.784851;
        double upper = 984.263336;
        LatencyHistogram single = new LatencyHistogram(new TreeMap<>(Map.of(lower, 0.0, upper, 1.0)), 1);

        assertThat(single.quantileMs(0.95)).isCloseTo(979.79, org.assertj.core.data.Offset.offset(0.01));
        assertThat(single.quantileMs(0.99)).isCloseTo(983.37, org.assertj.core.data.Offset.offset(0.01));
        assertThat(MetricsSampler.capped(single.quantileMs(0.95), 938.89)).isEqualTo(938.89);
        assertThat(MetricsSampler.capped(35.0, 938.89)).isEqualTo(35.0);          // por debajo: intacto
        assertThat(MetricsSampler.capped(Double.NaN, 938.89)).isNaN();             // sin trafico
        assertThat(MetricsSampler.capped(979.79, 0)).isEqualTo(979.79);            // sin maximo conocido
    }
}
