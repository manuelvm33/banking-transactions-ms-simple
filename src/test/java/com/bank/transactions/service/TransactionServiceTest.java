package com.bank.transactions.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.bank.transactions.dto.DepositRequest;
import com.bank.transactions.dto.TransactionResponse;
import com.bank.transactions.dto.TransferRequest;
import com.bank.transactions.dto.WithdrawalRequest;
import com.bank.transactions.entity.Account;
import com.bank.transactions.entity.AccountStatus;
import com.bank.transactions.entity.BankTransaction;
import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.exception.AccountNotOperableException;
import com.bank.transactions.exception.InsufficientFundsException;
import com.bank.transactions.exception.InvalidOperationException;
import com.bank.transactions.exception.ResourceNotFoundException;
import com.bank.transactions.repository.AccountRepository;
import com.bank.transactions.repository.BankTransactionRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Reglas de negocio de las operaciones en COP, con repositorios simulados (sin base de datos). */
@ExtendWith(MockitoExtension.class)
class TransactionServiceTest {

    @Mock
    private AccountRepository accountRepository;
    @Mock
    private BankTransactionRepository transactionRepository;

    private SimpleMeterRegistry meterRegistry;
    private TransactionService service;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        TransactionMetrics metrics = new TransactionMetrics(ObservationRegistry.NOOP, meterRegistry);
        service = new TransactionService(accountRepository, transactionRepository, metrics);
    }

    private static Account account(long id, String number, String balance) {
        return Account.builder().id(id).accountNumber(number)
                .balance(new BigDecimal(balance)).status(AccountStatus.ACTIVE).build();
    }

    private void stubSave() {
        when(transactionRepository.save(any(BankTransaction.class))).thenAnswer(invocation -> invocation.getArgument(0));
    }

    @Test
    void depositCreditsBalanceAndRecordsMetrics() {
        Account account = account(1, "1000000001", "100000.00");
        when(accountRepository.findForUpdate("1000000001")).thenReturn(Optional.of(account));
        stubSave();

        TransactionResponse response = service.deposit(new DepositRequest("1000000001", new BigDecimal("50000.25"), "cash"));

        assertThat(account.getBalance()).isEqualByComparingTo("150000.25");
        assertThat(response.type()).isEqualTo(TransactionType.DEPOSIT);
        assertThat(response.currency()).isEqualTo("COP");
        assertThat(response.amount()).isEqualByComparingTo("50000.25");
        assertThat(response.targetBalanceAfter()).isEqualByComparingTo("150000.25");
        assertThat(response.sourceAccountNumber()).isNull();
        assertThat(response.reference()).isNotBlank();
        assertThat(meterRegistry.counter(TransactionMetrics.COUNTER, "type", "DEPOSIT", "outcome", "success",
                "reason", "none").count()).isEqualTo(1);
        assertThat(meterRegistry.get(TransactionMetrics.AMOUNT).tag("type", "DEPOSIT").summary().totalAmount())
                .isEqualTo(50000.25);
    }

    @Test
    void withdrawalDebitsBalance() {
        Account account = account(1, "1000000001", "100000.00");
        when(accountRepository.findForUpdate("1000000001")).thenReturn(Optional.of(account));
        stubSave();

        TransactionResponse response = service.withdraw(new WithdrawalRequest("1000000001", new BigDecimal("40000.00"), null));

        assertThat(account.getBalance()).isEqualByComparingTo("60000.00");
        assertThat(response.sourceBalanceAfter()).isEqualByComparingTo("60000.00");
        assertThat(response.targetAccountNumber()).isNull();
    }

    @Test
    void withdrawalWithInsufficientFundsIsRejectedAndNothingIsSaved() {
        Account account = account(1, "1000000001", "20000.00");
        when(accountRepository.findForUpdate("1000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> service.withdraw(new WithdrawalRequest("1000000001", new BigDecimal("20000.01"), null)))
                .isInstanceOf(InsufficientFundsException.class)
                .hasMessage("Account 1000000001 has insufficient funds: balance 20000.00 COP, requested 20000.01 COP");

        assertThat(account.getBalance()).isEqualByComparingTo("20000.00");
        verify(transactionRepository, never()).save(any());
        assertThat(meterRegistry.counter(TransactionMetrics.COUNTER, "type", "WITHDRAWAL", "outcome", "rejected",
                "reason", "INSUFFICIENT_FUNDS").count()).isEqualTo(1);
    }

    @Test
    void blockedAccountCannotOperate() {
        Account account = account(1, "1000000001", "100.00");
        account.setStatus(AccountStatus.BLOCKED);
        when(accountRepository.findForUpdate("1000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> service.deposit(new DepositRequest("1000000001", BigDecimal.TEN, null)))
                .isInstanceOf(AccountNotOperableException.class)
                .hasMessage("Account 1000000001 is BLOCKED and does not allow transactions");
    }

    @Test
    void unknownAccountIsNotFound() {
        when(accountRepository.findForUpdate("9")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deposit(new DepositRequest("9", BigDecimal.TEN, null)))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Account '9' was not found");
    }

    @Test
    void transferMovesTheSameAmountAndLocksInAccountNumberOrder() {
        Account low = account(1, "1000000002", "100000.00");
        Account high = account(2, "2000000001", "10000.00");
        when(accountRepository.findForUpdate("1000000002")).thenReturn(Optional.of(low));
        when(accountRepository.findForUpdate("2000000001")).thenReturn(Optional.of(high));
        stubSave();

        // Origen con numero MAYOR: aun asi se bloquea primero la cuenta de numero menor.
        TransactionResponse response = service.transfer(new TransferRequest("2000000001", "1000000002",
                new BigDecimal("4000.00"), "payment"));

        InOrder lockOrder = inOrder(accountRepository);
        lockOrder.verify(accountRepository).findForUpdate("1000000002");
        lockOrder.verify(accountRepository).findForUpdate("2000000001");
        assertThat(high.getBalance()).isEqualByComparingTo("6000.00");
        assertThat(low.getBalance()).isEqualByComparingTo("104000.00");
        assertThat(response.amount()).isEqualByComparingTo("4000.00");
        assertThat(response.sourceBalanceAfter()).isEqualByComparingTo("6000.00");
        assertThat(response.targetBalanceAfter()).isEqualByComparingTo("104000.00");
    }

    @Test
    void failedTransferLeavesBothBalancesUntouched() {
        Account source = account(1, "1000000001", "1000.00");
        Account target = account(2, "2000000001", "0.00");
        when(accountRepository.findForUpdate("1000000001")).thenReturn(Optional.of(source));
        when(accountRepository.findForUpdate("2000000001")).thenReturn(Optional.of(target));

        assertThatThrownBy(() -> service.transfer(new TransferRequest("1000000001", "2000000001",
                new BigDecimal("1000.01"), null)))
                .isInstanceOf(InsufficientFundsException.class);

        // El debito falla antes del credito: ninguna cuenta cambia y no se registra nada.
        assertThat(source.getBalance()).isEqualByComparingTo("1000.00");
        assertThat(target.getBalance()).isEqualByComparingTo("0.00");
        verify(transactionRepository, never()).save(any());
    }

    @Test
    void transferToSameAccountIsRejectedBeforeLocking() {
        assertThatThrownBy(() -> service.transfer(new TransferRequest("1", "1", BigDecimal.ONE, null)))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessage("Source and target accounts must be different");
        verify(accountRepository, never()).findForUpdate(any());
    }

    @Test
    void historyRejectsInvertedDateRange() {
        Instant now = Instant.now();
        assertThatThrownBy(() -> service.history("1", null, now, now.minusSeconds(1), 0, 10))
                .isInstanceOf(InvalidOperationException.class)
                .hasMessage("'from' must be before 'to'");
    }

    @Test
    void unknownReferenceIsNotFound() {
        when(transactionRepository.findByReference("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.findByReference("nope"))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessage("Transaction 'nope' was not found");
    }
}
