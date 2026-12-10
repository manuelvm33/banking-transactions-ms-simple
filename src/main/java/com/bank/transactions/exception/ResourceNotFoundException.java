package com.bank.transactions.exception;

import org.springframework.http.HttpStatus;

/**
 * Recurso inexistente (cuenta, transaccion, traza). {@code resource} se pasa en ingles
 * ("Account", "Transaction", "Trace") porque forma parte del mensaje que recibe el cliente.
 */
public class ResourceNotFoundException extends BusinessException {

    public ResourceNotFoundException(String resource, Object identifier) {
        super(HttpStatus.NOT_FOUND, "RESOURCE_NOT_FOUND", resource + " '" + identifier + "' was not found");
    }
}
