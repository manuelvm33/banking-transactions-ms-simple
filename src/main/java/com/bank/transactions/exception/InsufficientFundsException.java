package com.bank.transactions.exception;

import java.math.BigDecimal;
import org.springframework.http.HttpStatus;

/** Saldo insuficiente para un retiro o una transferencia (importes en COP). */
public class InsufficientFundsException extends BusinessException {

    public InsufficientFundsException(String accountNumber, BigDecimal balance, BigDecimal requested) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "INSUFFICIENT_FUNDS",
                "Account " + accountNumber + " has insufficient funds: balance " + balance
                        + " COP, requested " + requested + " COP");
    }
}
