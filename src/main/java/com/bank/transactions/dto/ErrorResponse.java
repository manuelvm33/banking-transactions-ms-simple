package com.bank.transactions.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;

/**
 * Cuerpo de error comun a toda la API. Incluye los identificadores de diagnostico
 * (correlationId, requestId, traceId) para encontrar la peticion exacta en logs y trazas.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record ErrorResponse(Instant timestamp, int status, String error, String code, String message,
                            String path, String correlationId, String requestId, String traceId,
                            List<FieldError> details) {

    public record FieldError(String field, String message) {
    }
}
