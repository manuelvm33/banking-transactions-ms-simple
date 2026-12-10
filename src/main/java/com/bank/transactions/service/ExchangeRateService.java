package com.bank.transactions.service;

import com.bank.transactions.config.ExchangeProperties;
import com.bank.transactions.entity.CurrencyCode;
import com.bank.transactions.exception.InvalidOperationException;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.EnumMap;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Conversion INFORMATIVA de COP a USD o EUR (no mueve dinero ni se guarda en base de datos).
 *
 * <h2>Decision</h2>
 * Las cuentas y transacciones son solo en COP; la divisa es un dato informativo que en el futuro
 * usara el front. Por eso la conversion vive en su propio endpoint y las operaciones bancarias no
 * dependen de ella.
 *
 * <h2>Tasas fijas</h2>
 * Las tasas salen de {@code app.exchange.fixed-rates}, se leen una vez al arrancar y no cambian.
 * No se consulta ninguna API externa: es rapido, no necesita red y da resultados repetibles.
 * Si mas adelante se necesita la tasa real, se puede agregar una tarea diaria que descargue las
 * tasas y, si falla, conserve las anteriores.
 *
 * <p>Las tasas se expresan como "1 USD = X COP" (estilo TRM), que es como se leen en Colombia y no
 * pierde precision: 1 COP = 0.00024 USD tendria muy pocas cifras significativas.
 */
@Slf4j
@Service
public class ExchangeRateService {

    /** Moneda de todas las cuentas: la conversion siempre parte de aqui. */
    public static final CurrencyCode BASE = CurrencyCode.COP;
    public static final int RATE_SCALE = 4;
    public static final int AMOUNT_SCALE = 2;
    public static final String CONVERSIONS_METRIC = "banking.exchange.conversions";

    public record Conversion(BigDecimal amount, CurrencyCode from, CurrencyCode to, BigDecimal convertedAmount,
                             BigDecimal rate) {
    }

    /** "1 unidad de la divisa = X COP". Inmutable. */
    private final Map<CurrencyCode, BigDecimal> copPerUnit;
    private final MeterRegistry meterRegistry;

    public ExchangeRateService(ExchangeProperties properties, MeterRegistry meterRegistry) {
        // Falla al arrancar si falta una tasa: mejor no levantar que responder errores mas tarde.
        this.copPerUnit = validRates(properties.fixedRates());
        this.meterRegistry = meterRegistry;
        log.info("Exchange rates loaded from configuration: {}", copPerUnit);
    }

    /**
     * Convierte un importe en COP a {@code to} (USD o EUR). Division con redondeo bancario
     * (HALF_EVEN) a 2 decimales.
     */
    public Conversion convertFromCop(BigDecimal amount, CurrencyCode to) {
        if (to == BASE) {
            throw new InvalidOperationException("UNSUPPORTED_CURRENCY",
                    "Target currency must be USD or EUR; amounts are always in COP");
        }
        BigDecimal rate = copPerUnit.get(to);
        BigDecimal converted = amount.divide(rate, AMOUNT_SCALE, RoundingMode.HALF_EVEN);
        meterRegistry.counter(CONVERSIONS_METRIC, "currency", to.name()).increment();
        log.debug("Currency converted amount={} COP -> {} {} rate={}", amount, converted, to, rate);
        return new Conversion(amount, BASE, to, converted, rate);
    }

    /** Tasas vigentes, para el dashboard. */
    public Map<CurrencyCode, BigDecimal> rates() {
        return copPerUnit;
    }

    private static Map<CurrencyCode, BigDecimal> validRates(Map<CurrencyCode, BigDecimal> configured) {
        Map<CurrencyCode, BigDecimal> source = configured == null ? Map.of() : configured;
        Map<CurrencyCode, BigDecimal> rates = new EnumMap<>(CurrencyCode.class);
        for (CurrencyCode currency : CurrencyCode.values()) {
            if (currency == BASE) {
                continue;
            }
            BigDecimal rate = source.get(currency);
            if (rate == null || rate.signum() <= 0) {
                throw new IllegalStateException("app.exchange.fixed-rates." + currency
                        + " must be configured with a positive value (COP per 1 " + currency + ")");
            }
            rates.put(currency, rate.setScale(RATE_SCALE, RoundingMode.HALF_EVEN));
        }
        return Map.copyOf(rates);
    }
}
