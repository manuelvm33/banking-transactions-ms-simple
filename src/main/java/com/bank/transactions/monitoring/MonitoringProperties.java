package com.bank.transactions.monitoring;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Tamano de los buffers en memoria que alimentan el dashboard. Todos son acotados.
 *
 * @param sampleInterval cada cuanto se toma una muestra de metricas
 * @param maxSamples     muestras conservadas (180 x 5 s = 15 minutos)
 * @param maxLogs        ultimas lineas INFO/DEBUG/TRACE conservadas
 * @param maxErrorLogs   ultimas lineas WARN/ERROR conservadas, en un buffer aparte para que el
 *                       volumen de INFO no las desplace
 * @param maxTraces      ultimas trazas conservadas
 */
@ConfigurationProperties(prefix = "app.monitoring")
public record MonitoringProperties(@DefaultValue("5s") Duration sampleInterval,
                                   @DefaultValue("180") int maxSamples,
                                   @DefaultValue("500") int maxLogs,
                                   @DefaultValue("2000") int maxErrorLogs,
                                   @DefaultValue("200") int maxTraces) {
}
