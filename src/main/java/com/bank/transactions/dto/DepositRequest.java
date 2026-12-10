package com.bank.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Deposito en una cuenta. El importe siempre esta en COP (moneda unica). */
public record DepositRequest(
        @Schema(example = "1000000002") @NotBlank String accountNumber,
        @Schema(description = "Amount in COP", example = "150000.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
        @Schema(example = "Branch deposit") @Size(max = 255) String description) {
}
