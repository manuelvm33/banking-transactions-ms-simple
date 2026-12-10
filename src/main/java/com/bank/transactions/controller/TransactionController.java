package com.bank.transactions.controller;

import com.bank.transactions.dto.DepositRequest;
import com.bank.transactions.dto.PageResponse;
import com.bank.transactions.dto.StatementEntryResponse;
import com.bank.transactions.dto.TransactionResponse;
import com.bank.transactions.dto.TransferRequest;
import com.bank.transactions.dto.WithdrawalRequest;
import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.service.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/transactions")
@RequiredArgsConstructor
@Tag(name = "Transactions", description = "Deposits, withdrawals, transfers and history (single currency: COP)")
public class TransactionController {

    private final TransactionService transactionService;

    @PostMapping("/deposits")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Deposit",
            description = "Credits the account with the given COP amount")
    public TransactionResponse deposit(@Valid @RequestBody DepositRequest request) {
        return transactionService.deposit(request);
    }

    @PostMapping("/withdrawals")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Withdrawal", description = "Rejected with 422 INSUFFICIENT_FUNDS when the balance is not enough")
    public TransactionResponse withdraw(@Valid @RequestBody WithdrawalRequest request) {
        return transactionService.withdraw(request);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Transfer between accounts",
            description = "Atomic: debits the source and credits the target in the same database transaction")
    public TransactionResponse transfer(@Valid @RequestBody TransferRequest request) {
        return transactionService.transfer(request);
    }

    @GetMapping("/{reference}")
    @Operation(summary = "Transaction receipt by reference")
    public TransactionResponse findByReference(@PathVariable String reference) {
        return transactionService.findByReference(reference);
    }

    @GetMapping("/history/{accountNumber}")
    @Operation(summary = "Account transaction history",
            description = "Paged, newest first. Optional filters by type and date range (ISO-8601)")
    public PageResponse<StatementEntryResponse> history(
            @PathVariable String accountNumber,
            @RequestParam(required = false) TransactionType type,
            @Parameter(example = "2026-01-01T00:00:00Z")
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return transactionService.history(accountNumber, type, from, to, page, size);
    }
}
