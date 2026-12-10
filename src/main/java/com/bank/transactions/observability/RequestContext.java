package com.bank.transactions.observability;

import org.slf4j.MDC;

/**
 * Claves de diagnostico de la peticion actual. Viven en el MDC de SLF4J, asi que aparecen en
 * cada linea de log (texto y JSON) sin pasarlas a mano por cada metodo.
 *
 * <ul>
 *   <li><b>correlationId</b>: lo envia el cliente (X-Correlation-Id) o se genera. Agrupa varias
 *       peticiones de un mismo flujo de negocio, incluso entre servicios.</li>
 *   <li><b>requestId</b>: unico por peticion HTTP, siempre generado por este servicio.</li>
 *   <li><b>traceId/spanId</b>: los pone Micrometer Tracing (W3C trace context).</li>
 * </ul>
 */
public final class RequestContext {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
    public static final String REQUEST_ID_HEADER = "X-Request-Id";
    public static final String TRACE_ID_HEADER = "X-Trace-Id";

    public static final String CORRELATION_ID = "correlationId";
    public static final String REQUEST_ID = "requestId";
    public static final String TRACE_ID = "traceId";

    private RequestContext() {
    }

    public static String correlationId() {
        return MDC.get(CORRELATION_ID);
    }

    public static String requestId() {
        return MDC.get(REQUEST_ID);
    }

    public static String traceId() {
        return MDC.get(TRACE_ID);
    }
}
