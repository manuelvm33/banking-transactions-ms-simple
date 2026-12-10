package com.bank.transactions.exception;

import com.bank.transactions.entity.AccountStatus;
import org.springframework.http.HttpStatus;

/** La cuenta existe pero no esta ACTIVE (p. ej. BLOCKED): no admite movimientos. */
public class AccountNotOperableException extends BusinessException {

    public AccountNotOperableException(String accountNumber, AccountStatus status) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, "ACCOUNT_NOT_OPERABLE",
                "Account " + accountNumber + " is " + status + " and does not allow transactions");
    }
}
