package com.bank.transactions.entity;

/**
 * Estado de la operacion. Hoy solo se persisten operaciones completadas: las rechazadas
 * (fondos insuficientes, cuenta bloqueada) se revierten y quedan en logs y metricas.
 */
public enum TransactionStatus {
    COMPLETED
}
