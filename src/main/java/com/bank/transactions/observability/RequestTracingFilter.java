package com.bank.transactions.observability;

import io.micrometer.common.KeyValue;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.filter.ServerHttpObservationFilter;

/**
 * Punto de entrada de la observabilidad de cada peticion:
 * <ol>
 *   <li>Acepta o genera el Correlation ID y genera el Request ID; los pone en el MDC (logs), en
 *       las cabeceras de respuesta y como atributo del span HTTP (trazas).</li>
 *   <li>Devuelve el traceId en {@code X-Trace-Id} para que soporte encuentre la traza.</li>
 *   <li>Deja <b>una sola linea INFO por peticion</b> de negocio, al terminar (metodo, ruta, estado y
 *       duracion). traceId, spanId, correlationId y requestId viajan en el MDC: son campos del JSON,
 *       no texto del mensaje. La linea de inicio va en DEBUG. Nunca se registran cuerpos.</li>
 * </ol>
 * La gravedad de un fallo la registra {@code GlobalExceptionHandler} (WARN/ERROR con su causa); aqui
 * la linea de cierre es siempre INFO para no duplicar cada error.
 *
 * <p>El tiempo de respuesta lo mide {@code http.server.requests} (con histograma); este filtro ya no
 * registra un Timer propio.
 *
 * <p>Se ejecuta despues del filtro de observacion de Spring (que abre el span), para que el span ya
 * exista cuando se le anaden los identificadores.
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 2)
public class RequestTracingFilter extends OncePerRequestFilter {

    /** Solo se aceptan IDs de correlacion razonables: evita inyeccion en logs y cabeceras. */
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    private final ObjectProvider<Tracer> tracer;

    public RequestTracingFilter(ObjectProvider<Tracer> tracer) {
        this.tracer = tracer;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String correlationId = resolveCorrelationId(request.getHeader(RequestContext.CORRELATION_ID_HEADER));
        String requestId = UUID.randomUUID().toString();

        MDC.put(RequestContext.CORRELATION_ID, correlationId);
        MDC.put(RequestContext.REQUEST_ID, requestId);
        response.setHeader(RequestContext.CORRELATION_ID_HEADER, correlationId);
        response.setHeader(RequestContext.REQUEST_ID_HEADER, requestId);
        tagCurrentSpan(request, response, correlationId, requestId);

        boolean business = ObservedPaths.isBusinessRequest(request.getRequestURI());
        long start = System.nanoTime();
        if (business) {
            log.debug("HTTP request started method={} path={}", request.getMethod(), request.getRequestURI());
        }
        try {
            chain.doFilter(request, response);
        } finally {
            if (business) {
                log.info("HTTP request completed method={} path={} status={} durationMs={}",
                        request.getMethod(), request.getRequestURI(), response.getStatus(),
                        (System.nanoTime() - start) / 1_000_000);
            }
            MDC.remove(RequestContext.CORRELATION_ID);
            MDC.remove(RequestContext.REQUEST_ID);
        }
    }

    private void tagCurrentSpan(HttpServletRequest request, HttpServletResponse response,
                                String correlationId, String requestId) {
        ServerHttpObservationFilter.findObservationContext(request).ifPresent(context -> {
            context.addHighCardinalityKeyValue(KeyValue.of("correlation.id", correlationId));
            context.addHighCardinalityKeyValue(KeyValue.of("request.id", requestId));
        });
        Tracer current = tracer.getIfAvailable();
        Span span = current == null ? null : current.currentSpan();
        if (span != null) {
            response.setHeader(RequestContext.TRACE_ID_HEADER, span.context().traceId());
        }
    }

    static String resolveCorrelationId(String header) {
        if (header != null && SAFE_ID.matcher(header).matches()) {
            return header;
        }
        return UUID.randomUUID().toString();
    }
}
