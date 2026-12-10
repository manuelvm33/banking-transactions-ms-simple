package com.bank.transactions.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bank.transactions.config.ExchangeProperties;
import com.bank.transactions.entity.CurrencyCode;
import com.bank.transactions.exception.InvalidOperationException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Conversion informativa COP -> USD/EUR con tasas fijas de configuracion. */
class ExchangeRateServiceTest {

    /** Tasas fijas de prueba: 1 USD = 4000 COP, 1 EUR = 5000 COP. */
    private static final Map<CurrencyCode, BigDecimal> FIXED = Map.of(
            CurrencyCode.USD, new BigDecimal("4000"),
            CurrencyCode.EUR, new BigDecimal("5000"));

    private SimpleMeterRegistry meterRegistry;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
    }

    private ExchangeRateService service(Map<CurrencyCode, BigDecimal> fixed) {
        return new ExchangeRateService(new ExchangeProperties(fixed), meterRegistry);
    }

    @Test
    void convertsWithFixedRatesAndCountsTheConversion() {
        ExchangeRateService service = service(FIXED);

        ExchangeRateService.Conversion usd = service.convertFromCop(new BigDecimal("100000"), CurrencyCode.USD);
        ExchangeRateService.Conversion eur = service.convertFromCop(new BigDecimal("100000"), CurrencyCode.EUR);

        assertThat(usd.convertedAmount()).isEqualByComparingTo("25.00");
        assertThat(usd.rate()).isEqualByComparingTo("4000");
        assertThat(usd.from()).isEqualTo(CurrencyCode.COP);
        assertThat(eur.convertedAmount()).isEqualByComparingTo("20.00");
        assertThat(meterRegistry.counter(ExchangeRateService.CONVERSIONS_METRIC, "currency", "USD").count())
                .isEqualTo(1);
    }

    @Test
    void roundsHalfEvenToTwoDecimals() {
        ExchangeRateService service = service(FIXED);

        // Redondeo bancario: el 5 exacto va al par. 20/4000 = 0.005 -> 0.00 ; 60/4000 = 0.015 -> 0.02
        // (con HALF_UP el primero daria 0.01: acumulado en millones de operaciones, sesga hacia arriba).
        assertThat(service.convertFromCop(new BigDecimal("20"), CurrencyCode.USD).convertedAmount()).isEqualByComparingTo("0.00");
        assertThat(service.convertFromCop(new BigDecimal("60"), CurrencyCode.USD).convertedAmount()).isEqualByComparingTo("0.02");
    }

    @Test
    void copAsTargetIsRejected() {
        ExchangeRateService service = service(FIXED);

        assertThatThrownBy(() -> service.convertFromCop(BigDecimal.TEN, CurrencyCode.COP))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessage("Target currency must be USD or EUR; amounts are always in COP");
    }

    @Test
    void missingFixedRateFailsAtStartup() {
        assertThatThrownBy(() -> service(Map.of(CurrencyCode.USD, new BigDecimal("4000"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("app.exchange.fixed-rates.EUR");
    }
}
