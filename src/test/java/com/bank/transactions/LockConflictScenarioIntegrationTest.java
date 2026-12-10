package com.bank.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bank.transactions.monitoring.LogStore;
import com.bank.transactions.repository.AccountRepository;
import com.bank.transactions.service.TransactionMetrics;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * POST /api/demo/lock-conflict falla siempre con 503 ACCOUNT_LOCKED: otra transaccion retiene la
 * cuenta 3 s y el deposito solo espera 2 s (LOCK_TIMEOUT de H2).
 */
// Base H2 propia: el contexto de TransactionApiIntegrationTest usa "bankingdb" y DB_CLOSE_DELAY=-1 la
// mantiene viva entre contextos (el seed se insertaria dos veces).
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:lockdemo;MODE=MySQL;DATABASE_TO_LOWER=TRUE;"
        + "CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=FALSE;LOCK_TIMEOUT=2000")
@AutoConfigureMockMvc
@ActiveProfiles("local")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class LockConflictScenarioIntegrationTest {

    private static final String ACCOUNT = "DEMO-LOCK-001";
    private static final int RUNS = 2;

    @Autowired private MockMvc mvc;
    @Autowired private MeterRegistry meterRegistry;
    @Autowired private LogStore logStore;
    @Autowired private AccountRepository accountRepository;

    @Test
    void lockConflictAlwaysAnswers503AndChangesNothing() throws Exception {
        BigDecimal balanceBefore = balance();
        String traceId = null;

        for (int i = 0; i < RUNS; i++) {
            String body = mvc.perform(post("/api/demo/lock-conflict").header("X-Correlation-Id", "lock-demo-" + i))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1"))
                    .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"))
                    .andExpect(jsonPath("$.correlationId").value("lock-demo-" + i))
                    .andReturn().getResponse().getContentAsString();
            traceId = JsonPath.read(body, "$.traceId");
        }

        // Cuenta como fallo del servidor (5xx) con motivo ACCOUNT_LOCKED.
        assertThat(meterRegistry.get(TransactionMetrics.COUNTER).tags("type", "DEPOSIT", "outcome", "error",
                "reason", TransactionMetrics.LOCK_REASON).counter().count()).isEqualTo(RUNS);

        // Queda un log ERROR con el codigo, encontrable por traceId.
        LogStore.LogPage errors = logStore.query(new LogStore.LogQuery(LogStore.LogLevel.ERROR, null,
                traceId, null, null, 10));
        assertThat(errors.entries()).singleElement()
                .satisfies(entry -> assertThat(entry.fields()).containsEntry("code", "ACCOUNT_LOCKED"));

        // Ningun deposito se aplico y el otro hilo hizo rollback: el saldo no cambio.
        assertThat(balance()).isEqualByComparingTo(balanceBefore);
    }

    /** Verificacion de la solucion: si la cuenta se libera antes de los 2 s, el deposito espera y sale bien. */
    @Test
    void depositSucceedsWhenTheAccountIsReleasedBeforeTheTimeout() throws Exception {
        mvc.perform(post("/api/demo/lock-conflict").param("holdMs", "500"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("DEPOSIT"))
                .andExpect(jsonPath("$.targetAccountNumber").value(ACCOUNT));
    }

    private BigDecimal balance() {
        return accountRepository.findByAccountNumber(ACCOUNT).orElseThrow().getBalance();
    }
}
