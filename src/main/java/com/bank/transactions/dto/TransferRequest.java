package com.bank.transactions.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** Transferencia entre dos cuentas. El importe siempre esta en COP (moneda unica). */
public record TransferRequest(
        @Schema(example = "1000000002") @NotBlank String sourceAccountNumber,
        @Schema(example = "2000000001") @NotBlank String targetAccountNumber,
        @Schema(description = "Amount in COP", example = "100000.00")
        @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 2) BigDecimal amount,
        @Schema(example = "Utility payment") @Size(max = 255) String description) {
}
