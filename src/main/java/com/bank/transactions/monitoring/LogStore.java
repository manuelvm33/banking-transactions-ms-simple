package com.bank.transactions.monitoring;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.LoggerFactory;
import org.slf4j.event.KeyValuePair;
import org.springframework.stereotype.Component;

/**
 * Lineas de log de la aplicacion, en memoria, para el dashboard.
 *
 * <p>Se engancha como appender de Logback al logger raiz: recibe exactamente los mismos eventos
 * que la consola y el archivo JSON, con su MDC (traceId, spanId, correlationId, requestId) y sus
 * pares clave-valor estructurados ({@code log.atError().addKeyValue("accountId", ...)}).
 *
 * <p><b>Retencion por nivel.</b> WARN/ERROR van a un buffer propio ({@code max-error-logs}, 2 000
 * por defecto) y INFO/DEBUG/TRACE a otro ({@code max-logs}, 500). Con un buffer unico, el volumen
 * de INFO desplazaba los errores en segundos y "filtrar por ERROR" no encontraba nada. Ambos
 * buffers son acotados: ninguna estructura crece sin limite.
 */
@Component
public class LogStore {

    public enum LogLevel { TRACE, DEBUG, INFO, WARN, ERROR }

    public record LogEntry(long sequence, Instant timestamp, String level, String logger, String thread,
                           String message, String traceId, String spanId, String correlationId,
                           String requestId, Map<String, String> fields, String exception) {
    }

    /**
     * Criterios de consulta; todos opcionales.
     *
     * @param minLevel      nivel minimo (null = todos)
     * @param text          texto a buscar en el mensaje y en los campos estructurados
     * @param traceId       traceId exacto
     * @param correlationId correlationId exacto
     * @param since         ventana hacia atras desde ahora (null = toda la retencion)
     * @param limit         maximo de lineas devueltas (el conteo de coincidencias no se limita)
     */
    public record LogQuery(LogLevel minLevel, String text, String traceId, String correlationId,
                           Duration since, int limit) {

        public static LogQuery all(int limit) {
            return new LogQuery(null, null, null, null, null, limit);
        }
    }

    /**
     * Resultado de una consulta.
     *
     * @param matched  lineas que cumplen el filtro en toda la retencion de la ventana
     * @param entries  las {@code limit} mas recientes de ellas, de la mas reciente a la mas antigua
     */
    public record LogPage(int matched, List<LogEntry> entries, Retention retention) {
    }

    /** Ocupacion de cada buffer y la linea mas antigua que conserva. */
    public record Retention(int errorCapacity, int errorRetained, Instant oldestError,
                            int otherCapacity, int otherRetained, Instant oldestOther) {
    }

    private static final int MAX_STACKTRACE_CHARS = 4000;
    private static final String APPENDER_NAME = "IN_MEMORY_DASHBOARD";

    private final Buffer errors;
    private final Buffer others;
    private final Map<LogLevel, AtomicLong> totalsByLevel = new EnumMap<>(LogLevel.class);
    private final AtomicLong sequence = new AtomicLong();
    private Appender appender;

    public LogStore(MonitoringProperties properties) {
        this.errors = new Buffer(Math.max(10, properties.maxErrorLogs()));
        this.others = new Buffer(Math.max(10, properties.maxLogs()));
        for (LogLevel level : LogLevel.values()) {
            totalsByLevel.put(level, new AtomicLong());
        }
    }

    @PostConstruct
    void attach() {
        if (!(LoggerFactory.getILoggerFactory() instanceof LoggerContext context)) {
            return;
        }
        appender = new Appender();
        appender.setName(APPENDER_NAME);
        appender.setContext(context);
        appender.start();
        context.getLogger(Logger.ROOT_LOGGER_NAME).addAppender(appender);
    }

    @PreDestroy
    void detach() {
        if (appender != null && LoggerFactory.getILoggerFactory() instanceof LoggerContext context) {
            context.getLogger(Logger.ROOT_LOGGER_NAME).detachAppender(appender);
            appender.stop();
        }
    }

    void append(ILoggingEvent event) {
        Map<String, String> mdc = event.getMDCPropertyMap();
        LogLevel level = toLevel(event.getLevel());
        LogEntry entry = new LogEntry(sequence.incrementAndGet(), Instant.ofEpochMilli(event.getTimeStamp()),
                level.name(), event.getLoggerName(), event.getThreadName(),
                event.getFormattedMessage(), mdc.get("traceId"), mdc.get("spanId"), mdc.get("correlationId"),
                mdc.get("requestId"), fields(event.getKeyValuePairs()), stackTrace(event.getThrowableProxy()));
        totalsByLevel.get(level).incrementAndGet();
        (isErrorLevel(level) ? errors : others).add(entry);
    }

    /** Consulta sobre toda la retencion (los dos buffers), no solo sobre la ultima pagina. */
    public LogPage query(LogQuery query) {
        LogLevel threshold = query.minLevel() == null ? LogLevel.TRACE : query.minLevel();
        String needle = blankToNull(query.text());
        String traceId = blankToNull(query.traceId());
        String correlationId = blankToNull(query.correlationId());
        Instant from = query.since() == null ? null : Instant.now().minus(query.since());

        List<LogEntry> candidates = new ArrayList<>(errors.snapshot());
        if (!isErrorLevel(threshold)) {
            candidates.addAll(others.snapshot());
        }
        candidates.sort(Comparator.comparingLong(LogEntry::sequence).reversed());

        int matched = 0;
        List<LogEntry> page = new ArrayList<>();
        for (LogEntry entry : candidates) {
            if (LogLevel.valueOf(entry.level()).ordinal() < threshold.ordinal()
                    || (from != null && entry.timestamp().isBefore(from))
                    || (traceId != null && !traceId.equalsIgnoreCase(entry.traceId()))
                    || (correlationId != null && !correlationId.equals(entry.correlationId()))
                    || !matchesText(entry, needle)) {
                continue;
            }
            matched++;
            if (page.size() < query.limit()) {
                page.add(entry);
            }
        }
        return new LogPage(matched, page, retention());
    }

    public Retention retention() {
        return new Retention(errors.capacity, errors.size(), errors.oldest(),
                others.capacity, others.size(), others.oldest());
    }

    public Map<LogLevel, Long> totalsByLevel() {
        Map<LogLevel, Long> totals = new EnumMap<>(LogLevel.class);
        totalsByLevel.forEach((level, counter) -> totals.put(level, counter.get()));
        return totals;
    }

    private static boolean isErrorLevel(LogLevel level) {
        return level.ordinal() >= LogLevel.WARN.ordinal();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean matchesText(LogEntry entry, String needle) {
        if (needle == null) {
            return true;
        }
        String lower = needle.toLowerCase(Locale.ROOT);
        return contains(entry.message(), lower)
                || entry.fields().values().stream().anyMatch(value -> contains(value, lower));
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static Map<String, String> fields(List<KeyValuePair> pairs) {
        if (pairs == null || pairs.isEmpty()) {
            return Map.of();
        }
        Map<String, String> fields = new LinkedHashMap<>();
        pairs.forEach(pair -> fields.put(pair.key, String.valueOf(pair.value)));
        return fields;
    }

    private static LogLevel toLevel(Level level) {
        return switch (level.toInt()) {
            case Level.ERROR_INT -> LogLevel.ERROR;
            case Level.WARN_INT -> LogLevel.WARN;
            case Level.INFO_INT -> LogLevel.INFO;
            case Level.DEBUG_INT -> LogLevel.DEBUG;
            default -> LogLevel.TRACE;
        };
    }

    private static String stackTrace(IThrowableProxy proxy) {
        if (proxy == null) {
            return null;
        }
        String full = ThrowableProxyUtil.asString(proxy);
        return full.length() > MAX_STACKTRACE_CHARS ? full.substring(0, MAX_STACKTRACE_CHARS) + "..." : full;
    }

    /** Cola circular acotada: al llenarse descarta la linea mas antigua. */
    private static final class Buffer {
        private final int capacity;
        private final Deque<LogEntry> entries;

        Buffer(int capacity) {
            this.capacity = capacity;
            this.entries = new ArrayDeque<>(capacity);
        }

        synchronized void add(LogEntry entry) {
            if (entries.size() == capacity) {
                entries.removeFirst();
            }
            entries.addLast(entry);
        }

        synchronized List<LogEntry> snapshot() {
            return new ArrayList<>(entries);
        }

        synchronized int size() {
            return entries.size();
        }

        synchronized Instant oldest() {
            return entries.isEmpty() ? null : entries.peekFirst().timestamp();
        }
    }

    private final class Appender extends AppenderBase<ILoggingEvent> {
        @Override
        protected void append(ILoggingEvent event) {
            LogStore.this.append(event);
        }
    }
}
