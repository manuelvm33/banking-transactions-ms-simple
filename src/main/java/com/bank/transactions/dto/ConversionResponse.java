package com.bank.transactions.dto;

import com.bank.transactions.entity.CurrencyCode;
import com.bank.transactions.service.ExchangeRateService.Conversion;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;

/** Resultado de una conversion informativa. {@code rate} se expresa como "1 {to} = rate COP". */
public record ConversionResponse(
        @Schema(example = "100000.00") BigDecimal amount,
        @Schema(example = "COP") CurrencyCode from,
        @Schema(example = "USD") CurrencyCode to,
        @Schema(example = "25.00") BigDecimal convertedAmount,
        @Schema(description = "COP per 1 unit of the target currency", example = "4000.0000") BigDecimal rate) {

    public static ConversionResponse from(Conversion conversion) {
        return new ConversionResponse(conversion.amount(), conversion.from(), conversion.to(),
                conversion.convertedAmount(), conversion.rate());
    }
}
