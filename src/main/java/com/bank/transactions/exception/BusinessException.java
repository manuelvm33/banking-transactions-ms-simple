package com.bank.transactions.exception;

import lombok.Getter;
import org.springframework.http.HttpStatus;

/**
 * Error de negocio esperado. Lleva su estado HTTP y un codigo estable que el cliente puede
 * usar en lugar de interpretar el mensaje.
 *
 * <p>Convencion de idioma del proyecto: todo texto que sale de la aplicacion (mensajes de error de
 * la API, mensajes de validacion y logs) va en INGLES para mantener un solo idioma; la
 * documentacion del codigo (Javadoc y comentarios) va en espanol. El cliente debe decidir por
 * {@code code}, nunca por el texto del mensaje.
 */
@Getter
public abstract class BusinessException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    protected BusinessException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }
}
