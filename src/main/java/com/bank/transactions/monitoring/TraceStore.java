package com.bank.transactions.monitoring;

import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SpanExporter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.stereotype.Component;

/**
 * Exportador de spans de OpenTelemetry que guarda las ultimas trazas en memoria.
 *
 * <p>Spring Boot registra automaticamente cualquier bean {@link SpanExporter} en el
 * {@code SdkTracerProvider}: los spans que llegan aqui son los mismos que se enviarian a Jaeger
 * o Tempo con un exportador OTLP. El dashboard los usa para listar trazas y dibujar su cascada.
 */
@Component
public class TraceStore implements SpanExporter {

    public record SpanRecord(String traceId, String spanId, String parentSpanId, String name, String kind,
                             Instant start, long startEpochMicros, long durationMicros, boolean error,
                             Map<String, String> attributes) {
    }

    public record TraceSummary(String traceId, String rootName, Instant start, double durationMs, int spanCount,
                               boolean error, String status, String correlationId) {
    }

    private final int capacity;
    /** traceId -> spans, en orden de llegada; se descarta la traza mas antigua al llenarse. */
    private final LinkedHashMap<String, List<SpanRecord>> traces = new LinkedHashMap<>();

    public TraceStore(MonitoringProperties properties) {
        this.capacity = Math.max(10, properties.maxTraces());
    }

    @Override
    public CompletableResultCode export(Collection<SpanData> spans) {
        synchronized (traces) {
            for (SpanData span : spans) {
                traces.computeIfAbsent(span.getTraceId(), id -> new ArrayList<>()).add(toRecord(span));
            }
            while (traces.size() > capacity) {
                traces.remove(traces.keySet().iterator().next());
            }
        }
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode flush() {
        return CompletableResultCode.ofSuccess();
    }

    @Override
    public CompletableResultCode shutdown() {
        return CompletableResultCode.ofSuccess();
    }

    public List<TraceSummary> recent(int limit) {
        List<List<SpanRecord>> snapshot;
        synchronized (traces) {
            snapshot = traces.values().stream().map(List::copyOf).toList();
        }
        return snapshot.stream()
                .map(TraceStore::summarize)
                .sorted(Comparator.comparing(TraceSummary::start).reversed())
                .limit(limit)
                .toList();
    }

    public Optional<List<SpanRecord>> trace(String traceId) {
        synchronized (traces) {
            List<SpanRecord> spans = traces.get(traceId);
            return spans == null ? Optional.empty()
                    : Optional.of(spans.stream().sorted(Comparator.comparingLong(SpanRecord::startEpochMicros)).toList());
        }
    }

    private static TraceSummary summarize(List<SpanRecord> spans) {
        SpanRecord root = findRoot(spans);
        long start = spans.stream().mapToLong(SpanRecord::startEpochMicros).min().orElse(root.startEpochMicros());
        long end = spans.stream().mapToLong(s -> s.startEpochMicros() + s.durationMicros()).max()
                .orElse(root.startEpochMicros() + root.durationMicros());
        boolean error = spans.stream().anyMatch(SpanRecord::error);
        String status = root.attributes().getOrDefault("status", root.attributes().get("http.response.status_code"));
        return new TraceSummary(root.traceId(), root.name(), root.start(), (end - start) / 1000.0, spans.size(),
                error || (status != null && status.startsWith("5")), status,
                root.attributes().get("correlation.id"));
    }

    /** La raiz es el span sin padre dentro de la traza (o el mas largo si aun no llego). */
    private static SpanRecord findRoot(List<SpanRecord> spans) {
        var ids = spans.stream().map(SpanRecord::spanId).toList();
        return spans.stream()
                .filter(s -> s.parentSpanId() == null || !ids.contains(s.parentSpanId()))
                .max(Comparator.comparingLong(SpanRecord::durationMicros))
                .orElse(spans.get(0));
    }

    private static SpanRecord toRecord(SpanData span) {
        Map<String, String> attributes = new TreeMap<>();
        span.getAttributes().forEach((key, value) -> attributes.put(key.getKey(), String.valueOf(value)));
        long startMicros = span.getStartEpochNanos() / 1000;
        long durationMicros = (span.getEndEpochNanos() - span.getStartEpochNanos()) / 1000;
        String parent = span.getParentSpanContext().isValid() ? span.getParentSpanId() : null;
        boolean error = span.getStatus().getStatusCode() == StatusCode.ERROR || attributes.containsKey("error");
        return new SpanRecord(span.getTraceId(), span.getSpanId(), parent, span.getName(), span.getKind().name(),
                Instant.ofEpochSecond(0, span.getStartEpochNanos()), startMicros, durationMicros, error,
                attributes);
    }
}
