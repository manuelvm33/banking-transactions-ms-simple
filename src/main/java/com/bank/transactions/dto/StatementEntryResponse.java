package com.bank.transactions.dto;

import com.bank.transactions.entity.Account;
import com.bank.transactions.entity.BankTransaction;
import com.bank.transactions.entity.TransactionType;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Una linea del historial vista DESDE una cuenta: si el dinero entro (CREDIT) o salio (DEBIT),
 * cuanto (en COP) y el saldo resultante.
 */
public record StatementEntryResponse(String reference, TransactionType type, Direction direction,
                                     BigDecimal amount, String currency, BigDecimal balanceAfter,
                                     String counterpartyAccountNumber, String description, Instant createdAt) {

    public enum Direction { CREDIT, DEBIT }

    public static StatementEntryResponse from(BankTransaction tx, Long accountId) {
        boolean debit = tx.getSourceAccount() != null && tx.getSourceAccount().getId().equals(accountId);
        Account counterparty = debit ? tx.getTargetAccount() : tx.getSourceAccount();
        return new StatementEntryResponse(tx.getReference(), tx.getType(),
                debit ? Direction.DEBIT : Direction.CREDIT,
                tx.getAmount(), TransactionResponse.CURRENCY,
                debit ? tx.getSourceBalanceAfter() : tx.getTargetBalanceAfter(),
                counterparty == null ? null : counterparty.getAccountNumber(),
                tx.getDescription(), tx.getCreatedAt());
    }
}
