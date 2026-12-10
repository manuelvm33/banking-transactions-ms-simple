package com.bank.transactions.monitoring;

import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

/**
 * Histograma acumulado de latencias: limite superior de cada bucket (ms) -> peticiones con
 * duracion menor o igual (semantica {@code le} de Prometheus), mas el total de peticiones.
 *
 * <p>Es la misma informacion que exporta {@code http_server_requests_seconds_bucket}. Restando dos
 * fotos se obtiene el histograma de un intervalo, y de ahi los percentiles con la interpolacion
 * lineal de {@code histogram_quantile()}. Asi la tarjeta, el grafico y Prometheus usan una sola
 * fuente.
 */
public record LatencyHistogram(NavigableMap<Double, Double> cumulativeByUpperBoundMs, long count) {

    public static final LatencyHistogram EMPTY = new LatencyHistogram(new TreeMap<>(), 0);

    /** Histograma del intervalo entre {@code before} y esta foto. */
    public LatencyHistogram minus(LatencyHistogram before) {
        NavigableMap<Double, Double> delta = new TreeMap<>();
        for (Map.Entry<Double, Double> bucket : cumulativeByUpperBoundMs.entrySet()) {
            double previous = before.cumulativeByUpperBoundMs.getOrDefault(bucket.getKey(), 0.0);
            delta.put(bucket.getKey(), Math.max(0, bucket.getValue() - previous));
        }
        return new LatencyHistogram(delta, Math.max(0, count - before.count));
    }

    /**
     * Percentil {@code q} (0..1) en ms, interpolando dentro del bucket como Prometheus.
     * NaN si no hubo peticiones. Si el percentil cae por encima del ultimo bucket finito, devuelve
     * ese limite (igual que {@code histogram_quantile}).
     */
    public double quantileMs(double q) {
        if (count <= 0 || cumulativeByUpperBoundMs.isEmpty()) {
            return Double.NaN;
        }
        double rank = q * count;
        double lowerBound = 0;
        double lowerCount = 0;
        for (Map.Entry<Double, Double> bucket : cumulativeByUpperBoundMs.entrySet()) {
            double upperBound = bucket.getKey();
            double upperCount = bucket.getValue();
            if (upperCount >= rank) {
                if (upperCount == lowerCount) {
                    return upperBound;
                }
                return lowerBound + (upperBound - lowerBound) * (rank - lowerCount) / (upperCount - lowerCount);
            }
            lowerBound = upperBound;
            lowerCount = upperCount;
        }
        return cumulativeByUpperBoundMs.lastKey();
    }
}
