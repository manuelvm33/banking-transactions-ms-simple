package com.bank.transactions.exception;

import com.bank.transactions.dto.ErrorResponse;
import com.bank.transactions.observability.ObservedPaths;
import com.bank.transactions.observability.RequestContext;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Construye el cuerpo de error comun y cuenta cada error de la API de negocio
 * en {@code banking.errors} por estado y codigo: el dashboard grafica esa metrica.
 */
@Component
@RequiredArgsConstructor
public class ErrorResponseFactory {

    public static final String ERRORS_METRIC = "banking.errors";

    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public ErrorResponse build(HttpStatus status, String code, String message, String path) {
        return build(status, code, message, path, List.of());
    }

    public ErrorResponse build(HttpStatus status, String code, String message, String path,
                               List<ErrorResponse.FieldError> details) {
        // Solo la API de negocio: los 404 del dashboard (/api/monitoring/**) no son errores del servicio.
        if (ObservedPaths.isBusinessRequest(path)) {
            meterRegistry.counter(ERRORS_METRIC, "status", String.valueOf(status.value()), "code", code).increment();
        }
        return new ErrorResponse(clock.instant(), status.value(), status.getReasonPhrase(), code, message, path,
                RequestContext.correlationId(), RequestContext.requestId(), RequestContext.traceId(), details);
    }
}
