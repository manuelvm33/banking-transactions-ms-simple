package com.bank.transactions.monitoring;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.distribution.HistogramSnapshot;
import java.util.Collection;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Lecturas agregadas del {@link MeterRegistry}; devuelve 0 si la metrica aun no existe. */
@Component
@RequiredArgsConstructor
public class MeterReader {

    private final MeterRegistry registry;

    public Collection<Timer> timers(String name) {
        return registry.find(name).timers();
    }

    public Collection<Counter> counters(String name) {
        return registry.find(name).counters();
    }

    public Collection<DistributionSummary> summaries(String name) {
        return registry.find(name).summaries();
    }

    public double gauge(String name, String... tags) {
        return registry.find(name).tags(tags).gauges().stream().mapToDouble(Gauge::value)
                .filter(value -> !Double.isNaN(value)).sum();
    }

    /** Suma de gauges ignorando los valores negativos (p. ej. jvm.memory.max = -1 si no hay limite). */
    public double positiveGaugeSum(String name, String... tags) {
        return registry.find(name).tags(tags).gauges().stream().mapToDouble(Gauge::value)
                .filter(value -> !Double.isNaN(value) && value > 0).sum();
    }

    public double counterSum(String name, String... tags) {
        return registry.find(name).tags(tags).counters().stream().mapToDouble(Counter::count).sum();
    }

    public long timerCount(String name, String... tags) {
        return registry.find(name).tags(tags).timers().stream().mapToLong(Timer::count).sum();
    }

    public double timerTotalMs(String name, String... tags) {
        return registry.find(name).tags(tags).timers().stream()
                .mapToDouble(timer -> timer.totalTime(TimeUnit.MILLISECONDS)).sum();
    }

    /** Mayor {@code Timer.max()} entre las series con esos tags (ventana deslizante de ~2 min de Micrometer). */
    public double timerMaxMs(String name, String... tags) {
        return registry.find(name).tags(tags).timers().stream()
                .mapToDouble(timer -> timer.max(TimeUnit.MILLISECONDS)).max().orElse(0);
    }

    /**
     * Histograma acumulado de todos los Timers con ese nombre (todas las combinaciones de tags),
     * sumando bucket a bucket. Requiere {@code management.metrics.distribution.percentiles-histogram}
     * para ese nombre; sin buckets devuelve un histograma vacio.
     */
    public LatencyHistogram histogram(String name, String... tags) {
        NavigableMap<Double, Double> buckets = new TreeMap<>();
        long count = 0;
        for (Timer timer : registry.find(name).tags(tags).timers()) {
            HistogramSnapshot snapshot = timer.takeSnapshot();
            count += snapshot.count();
            for (CountAtBucket bucket : snapshot.histogramCounts()) {
                buckets.merge(bucket.bucket(TimeUnit.MILLISECONDS), bucket.count(), Double::sum);
            }
        }
        return new LatencyHistogram(buckets, count);
    }
}
