package com.bank.transactions.exception;

import org.springframework.http.HttpStatus;

/** Peticion bien formada que viola una regla de negocio (p. ej. transferir a la misma cuenta). */
public class InvalidOperationException extends BusinessException {

    public InvalidOperationException(String code, String message) {
        super(HttpStatus.UNPROCESSABLE_CONTENT, code, message);
    }
}
