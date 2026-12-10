package com.bank.transactions.service;

import com.bank.transactions.entity.TransactionType;
import com.bank.transactions.exception.BusinessException;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.math.BigDecimal;
import java.util.Locale;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

/**
 * Instrumentacion de las operaciones de negocio.
 *
 * <ul>
 *   <li>{@code banking.transaction} (Timer via Observation): tiempo de ejecucion por tipo; la misma
 *       observacion crea el span "transaction deposit|withdrawal|transfer" en la traza.</li>
 *   <li>{@code banking.transactions.total} (Counter): resultado por tipo (success/rejected/error) y
 *       motivo de rechazo.</li>
 *   <li>{@code banking.transaction.amount} (DistributionSummary): importes en COP por tipo de operacion.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
public class TransactionMetrics {

    public static final String TIMER = "banking.transaction";
    public static final String COUNTER = "banking.transactions.total";
    public static final String AMOUNT = "banking.transaction.amount";
    /** Motivo (tag {@code reason}) y codigo de error de un fallo al bloquear la cuenta. */
    public static final String LOCK_REASON = "ACCOUNT_LOCKED";

    private final ObservationRegistry observationRegistry;
    private final MeterRegistry meterRegistry;

    public <T> T observe(TransactionType type, Supplier<T> operation) {
        Observation observation = Observation.createNotStarted(TIMER, observationRegistry)
                .contextualName("transaction " + type.name().toLowerCase(Locale.ROOT))
                .lowCardinalityKeyValue("type", type.name());
        try {
            T result = observation.observe(operation);
            count(type, "success", "none");
            return result;
        } catch (BusinessException ex) {
            count(type, "rejected", ex.getCode());
            throw ex;
        } catch (PessimisticLockingFailureException ex) {
            // Conflicto de bloqueo transitorio: error del servidor (503) con motivo estable, no el
            // nombre de la clase de la excepcion.
            count(type, "error", LOCK_REASON);
            throw ex;
        } catch (RuntimeException ex) {
            count(type, "error", ex.getClass().getSimpleName());
            throw ex;
        }
    }

    public void recordAmount(TransactionType type, BigDecimal amount) {
        DistributionSummary.builder(AMOUNT)
                .description("Amount of completed transactions, in COP")
                .tag("type", type.name())
                .register(meterRegistry)
                .record(amount.doubleValue());
    }

    private void count(TransactionType type, String outcome, String reason) {
        meterRegistry.counter(COUNTER, "type", type.name(), "outcome", outcome, "reason", reason).increment();
    }
}
