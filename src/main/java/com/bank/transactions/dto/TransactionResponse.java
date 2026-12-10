package com.bank.transactions.dto;

import com.bank.transactions.entity.Account;
import com.bank.transactions.entity.BankTransaction;
import com.bank.transactions.entity.TransactionStatus;
import com.bank.transactions.entity.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Comprobante completo de una operacion (ambos lados de una transferencia). Importes y saldos en
 * COP; el campo {@code currency} se devuelve siempre como "COP" para que el cliente no tenga que
 * suponerlo.
 */
public record TransactionResponse(String reference, TransactionType type, TransactionStatus status,
                                  String sourceAccountNumber, String targetAccountNumber,
                                  BigDecimal amount, String currency,
                                  BigDecimal sourceBalanceAfter, BigDecimal targetBalanceAfter,
                                  String description, String correlationId, String traceId, Instant createdAt) {

    public static final String CURRENCY = "COP";

    public static TransactionResponse from(BankTransaction tx) {
        return new TransactionResponse(tx.getReference(), tx.getType(), tx.getStatus(),
                numberOf(tx.getSourceAccount()), numberOf(tx.getTargetAccount()),
                tx.getAmount(), CURRENCY, tx.getSourceBalanceAfter(), tx.getTargetBalanceAfter(),
                tx.getDescription(), tx.getCorrelationId(), tx.getTraceId(), tx.getCreatedAt());
    }

    private static String numberOf(Account account) {
        return account == null ? null : account.getAccountNumber();
    }
}
