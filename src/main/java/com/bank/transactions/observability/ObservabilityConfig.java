package com.bank.transactions.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

@Configuration
public class ObservabilityConfig {

    /**
     * Filtra observaciones (metricas http.server.requests y spans):
     * peticiones HTTP que no son de negocio (dashboard, actuator, estaticos): ver
     * {@link ObservedPaths}.
     */
    @Bean
    public ObservationPredicate businessObservationsOnly() {
        return (name, context) -> {
            if (context instanceof ServerRequestObservationContext serverContext) {
                return ObservedPaths.isBusinessRequest(serverContext.getCarrier().getRequestURI());
            }
            return true;
        };
    }
}
