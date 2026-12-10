package com.bank.transactions.observability;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import org.springframework.boot.json.JsonWriter;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * Ejemplo de personalizacion por codigo del logging estructurado (JSON).
 * <p>
 * Solo se usa con el perfil {@code structured-demo} (application-structured-demo.yml, propiedad
 * {@code logging.structured.json.customizer}). Sin ese perfil esta clase no se carga y los logs no cambian.
 * <p>
 * Agrega un campo calculado por cada evento: {@code severity}, la criticidad en lenguaje de negocio
 * segun el nivel del log (util para alertas o filtros en Kibana/Grafana).
 */
public class DemoStructuredLogCustomizer implements StructuredLoggingJsonMembersCustomizer<ILoggingEvent> {

    @Override
    public void customize(JsonWriter.Members<ILoggingEvent> members) {
        members.add("severity", (ILoggingEvent event) -> severityOf(event.getLevel()));
    }

    private static String severityOf(Level level) {
        if (level.isGreaterOrEqual(Level.ERROR)) {
            return "ALTA";
        }
        if (level.isGreaterOrEqual(Level.WARN)) {
            return "MEDIA";
        }
        return "BAJA";
    }
}
