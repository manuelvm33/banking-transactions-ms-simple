package com.bank.transactions.config;

import com.bank.transactions.entity.CurrencyCode;
import java.math.BigDecimal;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuracion de la conversion informativa COP -> USD/EUR.
 *
 * @param fixedRates tasas fijas expresadas como "1 unidad de la divisa = X COP" (estilo TRM).
 *                   Por ahora son la unica fuente de tasas: no se consulta ninguna API externa
 */
@ConfigurationProperties(prefix = "app.exchange")
public record ExchangeProperties(Map<CurrencyCode, BigDecimal> fixedRates) {
}
