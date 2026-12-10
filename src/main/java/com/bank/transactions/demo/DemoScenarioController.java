package com.bank.transactions.demo;

import com.bank.transactions.dto.DepositRequest;
import com.bank.transactions.dto.TransactionResponse;
import com.bank.transactions.repository.AccountRepository;
import com.bank.transactions.service.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.math.BigDecimal;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Error predecible para la demo: conflicto de bloqueo sobre una cuenta.
 *
 * <ol>
 *   <li>Un hilo aparte bloquea la cuenta {@link #ACCOUNT} y la retiene {@code holdMs} (3 s por defecto).</li>
 *   <li>Mientras tanto, la peticion intenta un deposito normal en esa misma cuenta.</li>
 *   <li>El deposito espera como maximo el timeout de bloqueo de la base de datos (2 s, ver
 *       {@code LOCK_TIMEOUT} en application.yml). Como 2 s &lt; 3 s, siempre falla:
 *       503 {@code ACCOUNT_LOCKED} con {@code Retry-After: 1}.</li>
 * </ol>
 * El hilo no guarda cambios (rollback): la cuenta queda igual.
 *
 * <p><b>Verificar la solucion:</b> con {@code holdMs} menor que 2000 (p. ej. 1000) la cuenta se libera
 * antes del timeout, el deposito espera y sale bien (200). Es la prueba de que la causa es el tiempo que
 * otra operacion retiene la cuenta.
 *
 * <p>Solo existe con el perfil {@code local} y {@code demo.scenarios.enabled=true}
 * (application-local.yml). En cualquier otro entorno la ruta no existe.
 */
@Slf4j
@RestController
@RequestMapping("/api/demo")
@Profile("local")
@ConditionalOnProperty(prefix = "demo.scenarios", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
@Tag(name = "Demo", description = "Predictable failure scenario (local profile only)")
public class DemoScenarioController {

    /** Cuenta reservada para esta demo (data.sql): no interfiere con las demas. */
    static final String ACCOUNT = "DEMO-LOCK-001";

    private final TransactionService transactionService;
    private final AccountRepository accountRepository;
    private final PlatformTransactionManager transactionManager;

    @PostMapping("/lock-conflict")
    @Operation(summary = "Deposit into DEMO-LOCK-001 while another transaction holds its lock",
            description = "With the default holdMs=3000 it always fails with 503 ACCOUNT_LOCKED and Retry-After: 1 "
                    + "(the deposit waits at most 2 s). With holdMs below 2000 the deposit waits and succeeds (200).")
    public synchronized TransactionResponse lockConflict(
            @Parameter(description = "How long the other transaction holds the account, in ms")
            @RequestParam(defaultValue = "3000") @Min(100) @Max(5000) long holdMs) throws InterruptedException {
        // synchronized: una demo a la vez, para que el resultado sea siempre el mismo.
        CountDownLatch accountLocked = new CountDownLatch(1);
        Thread holder = Thread.ofPlatform().name("demo-lock-holder").start(() -> holdLock(accountLocked, holdMs));
        try {
            // 1. Esperar a que el otro hilo tenga la cuenta bloqueada.
            if (!accountLocked.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Demo could not lock account " + ACCOUNT);
            }
            // 2. Deposito normal sobre la misma cuenta. Espera hasta 2 s: si la cuenta sigue ocupada,
            //    falla -> 503 (GlobalExceptionHandler); si se libera antes, el deposito sale bien.
            return transactionService.deposit(new DepositRequest(ACCOUNT, BigDecimal.ONE, "Lock conflict demo"));
        } finally {
            holder.join();
        }
    }

    /** Bloquea la cuenta, la retiene holdMs y hace rollback (no cambia nada). */
    private void holdLock(CountDownLatch accountLocked, long holdMs) {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            accountRepository.findForUpdate(ACCOUNT)
                    .orElseThrow(() -> new IllegalStateException("Seed account " + ACCOUNT + " is missing"));
            log.info("Demo: account {} locked for {} ms", ACCOUNT, holdMs);
            accountLocked.countDown();
            try {
                Thread.sleep(holdMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            status.setRollbackOnly();
        });
    }
}
