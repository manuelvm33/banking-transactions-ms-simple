package com.bank.transactions.controller;

import com.bank.transactions.dto.ErrorResponse;
import com.bank.transactions.exception.ErrorResponseFactory;
import com.bank.transactions.monitoring.LogStore;
import com.bank.transactions.monitoring.MetricsSampler;
import com.bank.transactions.monitoring.MonitoringService;
import com.bank.transactions.monitoring.TraceStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Datos reales de la aplicacion para el dashboard ({@code /index.html}).
 *
 * <p>Estas rutas no son API de negocio: no cuentan en {@code http.server.requests} ni en
 * {@code banking.errors}, no se trazan y sus errores no generan WARN (ver README, "Monitoreo").
 */
@RestController
@RequestMapping("/api/monitoring")
@RequiredArgsConstructor
@Tag(name = "Monitoring", description = "Metrics, time series, logs and traces for the dashboard")
public class MonitoringController {

    private final MonitoringService monitoringService;
    private final MetricsSampler metricsSampler;
    private final LogStore logStore;
    private final TraceStore traceStore;
    private final ErrorResponseFactory errors;

    @GetMapping("/summary")
    @Operation(summary = "Current state: HTTP, transactions, exchange rates, JVM, database, errors and logs")
    public MonitoringService.Summary summary() {
        return monitoringService.summary();
    }

    @GetMapping("/timeseries")
    @Operation(summary = "Periodic metric samples (every 5 s by default, last 15 min)")
    public List<MetricsSampler.Sample> timeseries() {
        return metricsSampler.samples();
    }

    @GetMapping("/logs")
    @Operation(summary = "Log lines (newest first), filtered over the whole retention: WARN/ERROR are kept "
            + "in their own buffer so INFO volume does not evict them")
    public LogStore.LogPage logs(
            @Parameter(description = "Minimum level") @RequestParam(required = false)
            @Pattern(regexp = "(?i)TRACE|DEBUG|INFO|WARN|ERROR") String level,
            @Parameter(description = "Text in the message or in the structured fields")
            @RequestParam(required = false) String q,
            @RequestParam(required = false) @Pattern(regexp = "[0-9a-fA-F]{1,32}") String traceId,
            @RequestParam(required = false) @Pattern(regexp = "[A-Za-z0-9._-]{1,64}") String correlationId,
            @Parameter(description = "Time window: 5m, 15m, 1h or all")
            @RequestParam(defaultValue = "all") @Pattern(regexp = "(?i)5m|15m|1h|all") String since,
            @RequestParam(defaultValue = "200") @Min(1) @Max(1000) int limit) {
        LogStore.LogLevel minLevel = level == null ? null : LogStore.LogLevel.valueOf(level.toUpperCase(Locale.ROOT));
        return logStore.query(new LogStore.LogQuery(minLevel, q, traceId, correlationId, window(since), limit));
    }

    @GetMapping("/traces")
    @Operation(summary = "Latest traces (summary)")
    public List<TraceStore.TraceSummary> traces(@RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        return traceStore.recent(limit);
    }

    /**
     * Spans de una traza. Si ya no esta en memoria (el buffer es acotado) responde 404 directamente:
     * es una consulta del dashboard, no un fallo del servicio, asi que no lanza excepcion, no genera
     * WARN y no cuenta en las metricas de error.
     */
    @GetMapping("/traces/{traceId}")
    @Operation(summary = "Spans of a trace, in start order (404 if it is no longer in memory)")
    public ResponseEntity<?> trace(@PathVariable String traceId, HttpServletRequest request) {
        return traceStore.trace(traceId)
                .<ResponseEntity<?>>map(ResponseEntity::ok)
                .orElseGet(() -> {
                    ErrorResponse body = errors.build(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND",
                            "Trace is not in memory", request.getRequestURI());
                    return ResponseEntity.status(HttpStatus.NOT_FOUND).body(body);
                });
    }

    private static Duration window(String since) {
        return switch (since.toLowerCase(Locale.ROOT)) {
            case "5m" -> Duration.ofMinutes(5);
            case "15m" -> Duration.ofMinutes(15);
            case "1h" -> Duration.ofHours(1);
            default -> null;
        };
    }
}
