package com.bank.transactions.service;

import com.bank.transactions.dto.DepositRequest;
import com.bank.transactions.dto.PageResponse;
import com.bank.transactions.dto.StatementEntryResponse;
import com.bank.transactions.dto.TransactionResponse;
import com.bank.transactions.dto.TransferRequest;
import com.bank.transactions.dto.WithdrawalRequest;
import com.bank.transactions.entity.Account;
import com.bank.transactions.entity.BankTransaction;
import com.bank.transactions.entity.TransactionStatus;
import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.exception.InvalidOperationException;
import com.bank.transactions.exception.ResourceNotFoundException;
import com.bank.transactions.observability.RequestContext;
import com.bank.transactions.repository.AccountRepository;
import com.bank.transactions.repository.BankTransactionRepository;
import com.bank.transactions.repository.TransactionSpecifications;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Depositos, retiros, transferencias e historial, todo en COP.
 *
 * <p>Cada operacion es una unica transaccion de base de datos: o se mueven los saldos Y se
 * registra la operacion, o no pasa nada. Las cuentas se leen con bloqueo de fila; en una
 * transferencia se bloquean siempre en el mismo orden (por numero de cuenta) para que dos
 * transferencias cruzadas A->B y B->A no se bloqueen mutuamente (deadlock).
 *
 * <p>Al no haber conversion de divisas, ninguna operacion llama a servicios externos mientras
 * tiene filas bloqueadas: la duracion del bloqueo depende solo de la base de datos.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TransactionService {

    static final int MAX_PAGE_SIZE = 100;

    private final AccountRepository accountRepository;
    private final BankTransactionRepository transactionRepository;
    private final TransactionMetrics metrics;

    @Transactional
    public TransactionResponse deposit(DepositRequest request) {
        return metrics.observe(TransactionType.DEPOSIT, () -> {
            Account account = lockAccount(request.accountNumber());
            account.credit(request.amount());

            BankTransaction transaction = newTransaction(TransactionType.DEPOSIT, request.amount(), request.description())
                    .targetAccount(account)
                    .targetBalanceAfter(account.getBalance())
                    .build();
            return complete(transaction);
        });
    }

    @Transactional
    public TransactionResponse withdraw(WithdrawalRequest request) {
        return metrics.observe(TransactionType.WITHDRAWAL, () -> {
            Account account = lockAccount(request.accountNumber());
            account.debit(request.amount());

            BankTransaction transaction = newTransaction(TransactionType.WITHDRAWAL, request.amount(), request.description())
                    .sourceAccount(account)
                    .sourceBalanceAfter(account.getBalance())
                    .build();
            return complete(transaction);
        });
    }

    @Transactional
    public TransactionResponse transfer(TransferRequest request) {
        return metrics.observe(TransactionType.TRANSFER, () -> {
            if (request.sourceAccountNumber().equals(request.targetAccountNumber())) {
                throw new InvalidOperationException("SAME_ACCOUNT_TRANSFER",
                        "Source and target accounts must be different");
            }
            // Orden de bloqueo fijo (numero de cuenta menor primero) para evitar deadlocks.
            Account source;
            Account target;
            if (request.sourceAccountNumber().compareTo(request.targetAccountNumber()) < 0) {
                source = lockAccount(request.sourceAccountNumber());
                target = lockAccount(request.targetAccountNumber());
            } else {
                target = lockAccount(request.targetAccountNumber());
                source = lockAccount(request.sourceAccountNumber());
            }

            source.debit(request.amount());
            target.credit(request.amount());

            BankTransaction transaction = newTransaction(TransactionType.TRANSFER, request.amount(), request.description())
                    .sourceAccount(source)
                    .sourceBalanceAfter(source.getBalance())
                    .targetAccount(target)
                    .targetBalanceAfter(target.getBalance())
                    .build();
            return complete(transaction);
        });
    }

    @Transactional(readOnly = true)
    public PageResponse<StatementEntryResponse> history(String accountNumber, TransactionType type,
                                                        Instant from, Instant to, int page, int size) {
        if (from != null && to != null && !from.isBefore(to)) {
            throw new InvalidOperationException("INVALID_DATE_RANGE", "'from' must be before 'to'");
        }
        Account account = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Account", accountNumber));
        PageRequest pageable = PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE),
                Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<BankTransaction> result = transactionRepository.findAll(
                TransactionSpecifications.history(account.getId(), type, from, to), pageable);
        log.debug("Transaction history accountNumber={} type={} page={} returned={} total={}",
                accountNumber, type, page, result.getNumberOfElements(), result.getTotalElements());
        return PageResponse.of(result, tx -> StatementEntryResponse.from(tx, account.getId()));
    }

    @Transactional(readOnly = true)
    public TransactionResponse findByReference(String reference) {
        return transactionRepository.findByReference(reference)
                .map(TransactionResponse::from)
                .orElseThrow(() -> new ResourceNotFoundException("Transaction", reference));
    }

    /**
     * Lee la cuenta bloqueando su fila hasta que termine la transaccion. Si otra operacion la tiene
     * bloqueada, espera; si la espera supera el timeout de la base de datos, falla y se responde 503.
     */
    private Account lockAccount(String accountNumber) {
        return accountRepository.findForUpdate(accountNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Account", accountNumber));
    }

    private BankTransaction.BankTransactionBuilder newTransaction(TransactionType type, BigDecimal amount,
                                                                  String description) {
        return BankTransaction.builder()
                .reference(UUID.randomUUID().toString())
                .type(type)
                .status(TransactionStatus.COMPLETED)
                .amount(amount)
                .description(description)
                .correlationId(RequestContext.correlationId())
                .traceId(RequestContext.traceId());
    }

    private TransactionResponse complete(BankTransaction transaction) {
        BankTransaction saved = transactionRepository.save(transaction);
        metrics.recordAmount(saved.getType(), saved.getAmount());
        log.debug("Transaction completed reference={} type={} amount={} COP source={} target={}",
                saved.getReference(), saved.getType(), saved.getAmount(),
                saved.getSourceAccount() == null ? "-" : saved.getSourceAccount().getAccountNumber(),
                saved.getTargetAccount() == null ? "-" : saved.getTargetAccount().getAccountNumber());
        return TransactionResponse.from(saved);
    }
}
