package com.bank.transactions.entity;

/**
 * Divisas que conoce el servicio de tipos de cambio.
 *
 * <p>Las cuentas y las transacciones estan siempre en {@link #COP}. USD y EUR solo se usan en la
 * conversion informativa ({@code GET /api/exchange/convert}): no son monedas de cuenta.
 */
public enum CurrencyCode {
    COP,
    USD,
    EUR
}
