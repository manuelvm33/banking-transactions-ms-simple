package com.bank.transactions.observability;

/**
 * Decide que peticiones son "de negocio". Las del propio dashboard (sondeo cada pocos segundos),
 * actuator y los archivos estaticos no se trazan ni cuentan en las metricas de la API: si no,
 * el monitoreo se mediria a si mismo y ocultaria el trafico real.
 */
public final class ObservedPaths {

    private ObservedPaths() {
    }

    public static boolean isBusinessRequest(String uri) {
        if (uri == null) {
            return false;
        }
        return uri.startsWith("/api/") && !uri.startsWith("/api/monitoring");
    }
}
