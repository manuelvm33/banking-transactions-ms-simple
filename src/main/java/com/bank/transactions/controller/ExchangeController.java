package com.bank.transactions.controller;

import com.bank.transactions.dto.ConversionResponse;
import com.bank.transactions.entity.CurrencyCode;
import com.bank.transactions.service.ExchangeRateService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Conversor informativo COP -> USD/EUR. Pensado para que un front muestre "cuanto es en dolares o
 * euros" un importe en pesos. No modifica saldos ni guarda nada: es independiente de
 * {@link TransactionController}.
 *
 * <p>Es GET porque es una consulta sin efectos secundarios (idempotente y cacheable).
 */
@RestController
@RequestMapping("/api/exchange")
@RequiredArgsConstructor
@Tag(name = "Exchange", description = "Informational COP -> USD/EUR conversion (does not move money)")
public class ExchangeController {

    private final ExchangeRateService exchangeRateService;

    @GetMapping("/convert")
    @Operation(summary = "Convert a COP amount to USD or EUR",
            description = "Uses the fixed rates from the configuration (1 USD/EUR = X COP)")
    public ConversionResponse convert(
            @Parameter(description = "Amount in COP", example = "100000")
            @RequestParam @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
            @Parameter(description = "Target currency: USD or EUR", example = "USD")
            @RequestParam CurrencyCode to) {
        return ConversionResponse.from(exchangeRateService.convertFromCop(amount, to));
    }
}
