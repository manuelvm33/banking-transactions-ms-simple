package com.bank.transactions.repository;

import com.bank.transactions.entity.BankTransaction;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

@Repository
public interface BankTransactionRepository extends JpaRepository<BankTransaction, Long>,
        JpaSpecificationExecutor<BankTransaction> {

    @EntityGraph(attributePaths = {"sourceAccount", "targetAccount"})
    Optional<BankTransaction> findByReference(String reference);

    /** Historial filtrado (ver {@code TransactionSpecifications}); carga las cuentas en la misma consulta. */
    @Override
    @EntityGraph(attributePaths = {"sourceAccount", "targetAccount"})
    Page<BankTransaction> findAll(Specification<BankTransaction> specification, Pageable pageable);
}
