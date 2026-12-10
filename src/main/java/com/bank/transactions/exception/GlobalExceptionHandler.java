package com.bank.transactions.exception;

import com.bank.transactions.dto.ErrorResponse;
import com.bank.transactions.observability.ObservedPaths;
import com.bank.transactions.service.TransactionMetrics;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.event.Level;
import org.slf4j.spi.LoggingEventBuilder;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Traduce excepciones a respuestas JSON homogeneas ({@link ErrorResponse}).
 *
 * <p>Diagnostico de errores: los errores de negocio esperados se registran en WARN sin traza; los
 * inesperados en ERROR con la traza completa. Los datos variables (codigo, ruta, cuenta, detalle) van
 * como <b>campos estructurados</b> del log ({@code addKeyValue}), y traceId/spanId/correlationId en el
 * MDC; el texto del mensaje es fijo, asi se puede agrupar y buscar. Al cliente nunca se le envian
 * detalles internos, solo el correlationId/requestId/traceId con los que soporte encuentra el log.
 *
 * <p>Las peticiones del propio dashboard ({@code /api/monitoring/**}, ver {@link ObservedPaths}) se
 * registran en DEBUG: un 404 de una traza que ya salio del buffer no es una senal del servicio.
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class GlobalExceptionHandler {

    /** Segundos que el cliente debe esperar antes de reintentar un conflicto de bloqueo. */
    static final String LOCK_RETRY_AFTER_SECONDS = "1";

    private final ErrorResponseFactory errors;

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException ex, HttpServletRequest request) {
        rejection(request, "Business rule rejected request")
                .addKeyValue("code", ex.getCode())
                .addKeyValue("detail", ex.getMessage())
                .log();
        return respond(errors.build(ex.getStatus(), ex.getCode(), ex.getMessage(), request.getRequestURI()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ErrorResponse> handleValidation(MethodArgumentNotValidException ex, HttpServletRequest request) {
        List<ErrorResponse.FieldError> details = ex.getBindingResult().getFieldErrors().stream()
                .map(error -> new ErrorResponse.FieldError(error.getField(), error.getDefaultMessage()))
                .toList();
        rejection(request, "Validation failed")
                .addKeyValue("code", "VALIDATION_ERROR")
                .addKeyValue("fields", details.stream().map(ErrorResponse.FieldError::field).toList())
                .log();
        return respond(errors.build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Request has invalid fields",
                request.getRequestURI(), details));
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<ErrorResponse> handleMethodValidation(HandlerMethodValidationException ex,
                                                                HttpServletRequest request) {
        List<ErrorResponse.FieldError> details = ex.getParameterValidationResults().stream()
                .flatMap(result -> result.getResolvableErrors().stream()
                        .map(error -> new ErrorResponse.FieldError(result.getMethodParameter().getParameterName(),
                                error.getDefaultMessage())))
                .toList();
        rejection(request, "Parameter validation failed")
                .addKeyValue("code", "VALIDATION_ERROR")
                .addKeyValue("fields", details.stream().map(ErrorResponse.FieldError::field).toList())
                .log();
        return respond(errors.build(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Invalid request parameters",
                request.getRequestURI(), details));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class})
    public ResponseEntity<ErrorResponse> handleBadRequest(Exception ex, HttpServletRequest request) {
        rejection(request, "Malformed request")
                .addKeyValue("code", "MALFORMED_REQUEST")
                .addKeyValue("exception", ex.getClass().getSimpleName())
                .log();
        return respond(errors.build(HttpStatus.BAD_REQUEST, "MALFORMED_REQUEST",
                "Request could not be parsed (JSON, types or parameters)", request.getRequestURI()));
    }

    @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleConcurrentUpdate(ObjectOptimisticLockingFailureException ex,
                                                                HttpServletRequest request) {
        rejection(request, "Concurrent modification")
                .addKeyValue("code", "CONCURRENT_MODIFICATION")
                .addKeyValue("entity", ex.getPersistentClassName())
                .log();
        return respond(errors.build(HttpStatus.CONFLICT, "CONCURRENT_MODIFICATION",
                "Resource was modified by another operation; please retry", request.getRequestURI()));
    }

    /**
     * La cuenta estaba bloqueada por otra operacion y la espera supero el timeout de la base de datos
     * (2 s en H2). Spring lo entrega como {@link PessimisticLockingFailureException}.
     *
     * <p><b>Decision: 503 + Retry-After.</b> No es culpa del cliente (la misma peticion, un segundo
     * despues, funciona) ni un fallo inesperado: es un conflicto pasajero. 503 dice "reintenta" y
     * {@code Retry-After} dice cuando.
     */
    @ExceptionHandler(PessimisticLockingFailureException.class)
    public ResponseEntity<ErrorResponse> handleLockTimeout(PessimisticLockingFailureException ex,
                                                           HttpServletRequest request) {
        log.atError()
                .setMessage("Account lock not acquired; responding 503 so the client retries")
                .addKeyValue("code", TransactionMetrics.LOCK_REASON)
                .addKeyValue("path", request.getRequestURI())
                .addKeyValue("exception", ex.getClass().getSimpleName())
                .log();
        ErrorResponse body = errors.build(HttpStatus.SERVICE_UNAVAILABLE, TransactionMetrics.LOCK_REASON,
                "Account is being updated by another operation; retry shortly", request.getRequestURI());
        return ResponseEntity.status(body.status()).header(HttpHeaders.RETRY_AFTER, LOCK_RETRY_AFTER_SECONDS)
                .body(body);
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorResponse> handleNoResource(NoResourceFoundException ex, HttpServletRequest request) {
        return respond(errors.build(HttpStatus.NOT_FOUND, "NOT_FOUND", "Route not found", request.getRequestURI()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorResponse> handleMethod(HttpRequestMethodNotSupportedException ex,
                                                      HttpServletRequest request) {
        return respond(errors.build(HttpStatus.METHOD_NOT_ALLOWED, "METHOD_NOT_ALLOWED", ex.getMessage(),
                request.getRequestURI()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception ex, HttpServletRequest request) {
        log.atError()
                .setMessage("Unexpected error")
                .addKeyValue("code", "INTERNAL_ERROR")
                .addKeyValue("path", request.getRequestURI())
                .addKeyValue("method", request.getMethod())
                .addKeyValue("exception", ex.getClass().getName())
                .setCause(ex)
                .log();
        return respond(errors.build(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "Internal error. Please provide the correlationId to support", request.getRequestURI()));
    }

    /** WARN para la API de negocio; DEBUG para el dashboard y actuator. Incluye siempre la ruta. */
    private static LoggingEventBuilder rejection(HttpServletRequest request, String message) {
        Level level = ObservedPaths.isBusinessRequest(request.getRequestURI()) ? Level.WARN : Level.DEBUG;
        return log.atLevel(level).setMessage(message).addKeyValue("path", request.getRequestURI());
    }

    private static ResponseEntity<ErrorResponse> respond(ErrorResponse body) {
        return ResponseEntity.status(body.status()).body(body);
    }
}
