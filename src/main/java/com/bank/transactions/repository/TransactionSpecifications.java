package com.bank.transactions.repository;

import com.bank.transactions.entity.BankTransaction;
import com.bank.transactions.entity.TransactionType;
import java.time.Instant;
import org.springframework.data.jpa.domain.Specification;

/** Filtros del historial de transacciones. Cada filtro nulo se ignora. */
public final class TransactionSpecifications {

    private TransactionSpecifications() {
    }

    public static Specification<BankTransaction> history(Long accountId, TransactionType type,
                                                         Instant from, Instant to) {
        Specification<BankTransaction> specification = involvesAccount(accountId);
        if (type != null) {
            specification = specification.and(hasType(type));
        }
        if (from != null) {
            specification = specification.and(createdFrom(from));
        }
        if (to != null) {
            specification = specification.and(createdBefore(to));
        }
        return specification;
    }

    static Specification<BankTransaction> involvesAccount(Long accountId) {
        return (root, query, cb) -> cb.or(
                cb.equal(root.get("sourceAccount").get("id"), accountId),
                cb.equal(root.get("targetAccount").get("id"), accountId));
    }

    static Specification<BankTransaction> hasType(TransactionType type) {
        return (root, query, cb) -> cb.equal(root.get("type"), type);
    }

    static Specification<BankTransaction> createdFrom(Instant from) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("createdAt"), from);
    }

    static Specification<BankTransaction> createdBefore(Instant to) {
        return (root, query, cb) -> cb.lessThan(root.get("createdAt"), to);
    }
}
