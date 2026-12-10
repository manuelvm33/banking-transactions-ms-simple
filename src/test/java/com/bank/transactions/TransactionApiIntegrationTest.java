package com.bank.transactions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Pila completa (controladores, servicios, JPA sobre H2 modo MySQL con los datos semilla,
 * observabilidad y monitoreo). Sin autenticacion. Todo en COP; la conversion informativa usa las
 * tasas fijas de application.yml (sin red).
 */
@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class TransactionApiIntegrationTest {

    @Autowired
    private MockMvc mvc;

    private ResultActions postJson(String path, String json) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    /** Saldo actual leido del ultimo movimiento del historial (no hay endpoint de cuentas). */
    private BigDecimal lastBalance(String accountNumber) throws Exception {
        String body = mvc.perform(get("/api/transactions/history/" + accountNumber).param("size", "1"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return new BigDecimal(JsonPath.read(body, "$.content[0].balanceAfter").toString());
    }

    @Test
    void depositAppearsInHistoryAndByReference() throws Exception {
        String body = postJson("/api/transactions/deposits",
                "{\"accountNumber\":\"2000000001\",\"amount\":100000,\"description\":\"it\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("DEPOSIT"))
                .andExpect(jsonPath("$.amount").value(100000))
                .andExpect(jsonPath("$.currency").value("COP"))
                .andExpect(jsonPath("$.targetAccountNumber").value("2000000001"))
                .andExpect(jsonPath("$.correlationId").value(notNullValue()))
                .andReturn().getResponse().getContentAsString();
        String reference = JsonPath.read(body, "$.reference");

        mvc.perform(get("/api/transactions/history/2000000001").param("type", "DEPOSIT"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[*].reference").value(hasItem(reference)))
                .andExpect(jsonPath("$.content[0].direction").value("CREDIT"))
                .andExpect(jsonPath("$.content[0].currency").value("COP"));

        mvc.perform(get("/api/transactions/" + reference))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.targetAccountNumber").value("2000000001"));
    }

    @Test
    void withdrawalDebitsTheAccount() throws Exception {
        postJson("/api/transactions/withdrawals", "{\"accountNumber\":\"1000000002\",\"amount\":25000.50}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("WITHDRAWAL"))
                .andExpect(jsonPath("$.sourceAccountNumber").value("1000000002"))
                .andExpect(jsonPath("$.targetAccountNumber").doesNotExist());

        mvc.perform(get("/api/transactions/history/1000000002").param("type", "WITHDRAWAL"))
                .andExpect(jsonPath("$.content[0].direction").value("DEBIT"));
    }

    @Test
    void transferMovesTheSameAmountBetweenAccounts() throws Exception {
        String body = postJson("/api/transactions/transfers",
                "{\"sourceAccountNumber\":\"1000000002\",\"targetAccountNumber\":\"3000000001\",\"amount\":40000}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").value(40000))
                .andExpect(jsonPath("$.currency").value("COP"))
                .andReturn().getResponse().getContentAsString();
        BigDecimal targetAfter = new BigDecimal(JsonPath.read(body, "$.targetBalanceAfter").toString());

        // El historial de la cuenta destino refleja el saldo resultante de la transferencia.
        assertThat(lastBalance("3000000001")).isEqualByComparingTo(targetAfter);
    }

    @Test
    void businessAndValidationErrorsHaveStableCodesAndEnglishMessages() throws Exception {
        postJson("/api/transactions/withdrawals", "{\"accountNumber\":\"2000000001\",\"amount\":999999999}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_FUNDS"));
        postJson("/api/transactions/deposits", "{\"accountNumber\":\"3000000002\",\"amount\":5}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ACCOUNT_NOT_OPERABLE"))
                .andExpect(jsonPath("$.message").value("Account 3000000002 is BLOCKED and does not allow transactions"));
        // Los mensajes de Bean Validation salen en ingles aunque el cliente pida espanol.
        mvc.perform(post("/api/transactions/deposits").header("Accept-Language", "es-CO")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"accountNumber\":\"\",\"amount\":-1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.message").value("Request has invalid fields"))
                .andExpect(jsonPath("$.details.length()").value(2))
                .andExpect(jsonPath("$.details[?(@.field == 'accountNumber')].message").value(hasItem("must not be blank")));
        postJson("/api/transactions/transfers",
                "{\"sourceAccountNumber\":\"1000000001\",\"targetAccountNumber\":\"1000000001\",\"amount\":5}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("SAME_ACCOUNT_TRANSFER"));
        postJson("/api/transactions/deposits", "{\"accountNumber\":\"0000000000\",\"amount\":5}")
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Account '0000000000' was not found"));
        postJson("/api/transactions/deposits", "{\"accountNumber\":\"1000000001\",\"amount\":\"abc\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void historyAndReferenceErrors() throws Exception {
        mvc.perform(get("/api/transactions/history/1000000001")
                        .param("from", "2026-12-02T00:00:00Z").param("to", "2026-12-01T00:00:00Z"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("INVALID_DATE_RANGE"));
        mvc.perform(get("/api/transactions/history/1000000001").param("size", "500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get("/api/transactions/does-not-exist"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
    }

    @Test
    void convertsCopToUsdAndEurWithFixedRates() throws Exception {
        mvc.perform(get("/api/exchange/convert").param("amount", "100000").param("to", "USD"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("COP"))
                .andExpect(jsonPath("$.to").value("USD"))
                .andExpect(jsonPath("$.convertedAmount").value(25.00))
                .andExpect(jsonPath("$.rate").value(4000))
                .andExpect(jsonPath("$.rateSource").doesNotExist())
                .andExpect(jsonPath("$.rateUpdatedAt").doesNotExist());
        mvc.perform(get("/api/exchange/convert").param("amount", "87000").param("to", "EUR"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.convertedAmount").value(20.00));
    }

    @Test
    void conversionErrors() throws Exception {
        mvc.perform(get("/api/exchange/convert").param("amount", "1000").param("to", "COP"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("UNSUPPORTED_CURRENCY"));
        mvc.perform(get("/api/exchange/convert").param("amount", "1000").param("to", "JPY"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
        mvc.perform(get("/api/exchange/convert").param("amount", "-5").param("to", "USD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        mvc.perform(get("/api/exchange/convert").param("to", "USD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("MALFORMED_REQUEST"));
    }

    @Test
    void errorsCarryDiagnosticIds() throws Exception {
        mvc.perform(get("/api/transactions/does-not-exist").header("X-Correlation-Id", "it-correlation-42"))
                .andExpect(header().string("X-Correlation-Id", "it-correlation-42"))
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(jsonPath("$.correlationId").value("it-correlation-42"))
                .andExpect(jsonPath("$.requestId").value(notNullValue()));
    }

    @Test
    void correlationIdIsStoredWithTheTransaction() throws Exception {
        mvc.perform(post("/api/transactions/deposits").header("X-Correlation-Id", "it-deposit-7")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountNumber\":\"1000000001\",\"amount\":1000}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Correlation-Id", "it-deposit-7"))
                .andExpect(jsonPath("$.correlationId").value("it-deposit-7"));
    }

    @Test
    void monitoringReflectsRealTraffic() throws Exception {
        postJson("/api/transactions/deposits", "{\"accountNumber\":\"1000000002\",\"amount\":1}")
                .andExpect(status().isCreated());
        mvc.perform(get("/api/exchange/convert").param("amount", "4000").param("to", "USD"))
                .andExpect(status().isOk());

        mvc.perform(get("/api/monitoring/summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.application").value("banking-transactions-ms-simple"))
                .andExpect(jsonPath("$.transactions.volumeCopByType.DEPOSIT").value(notNullValue()))
                .andExpect(jsonPath("$.exchange.copPerUnit.USD").value(4000))
                .andExpect(jsonPath("$.exchange.conversions.USD").value(notNullValue()));
        mvc.perform(get("/api/monitoring/logs").param("q", "HTTP request completed").param("since", "5m"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(greaterThan(0)))
                .andExpect(jsonPath("$.entries[0].logger").value("com.bank.transactions.observability.RequestTracingFilter"))
                .andExpect(jsonPath("$.entries[0].traceId").value(notNullValue()));
        mvc.perform(get("/api/monitoring/logs").param("since", "2d")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/monitoring/timeseries")).andExpect(status().isOk());
        mvc.perform(get("/api/monitoring/traces")).andExpect(status().isOk());
    }

    /** A1/A2: p95 desde los buckets de http.server.requests y maximo distinto de 0 tras haber trafico. */
    @Test
    void latencyCardUsesHistogramBucketsAndMaxIsRecorded() throws Exception {
        for (int i = 0; i < 5; i++) {
            mvc.perform(get("/api/transactions/history/1000000001").param("size", "1")).andExpect(status().isOk());
        }
        mvc.perform(get("/api/monitoring/summary"))
                .andExpect(jsonPath("$.http.percentileWindowSeconds").value(300))
                .andExpect(jsonPath("$.http.percentileRequests").value(greaterThan(0)))
                .andExpect(jsonPath("$.http.p95Ms").value(greaterThan(0.0)))
                .andExpect(jsonPath("$.http.maxMs").value(greaterThan(0.0)))
                .andExpect(jsonPath("$.endpoints[?(@.uri == '/api/transactions/history/{accountNumber}')].maxMs")
                        .value(hasItem(greaterThan(0.0))));
        String prometheus = mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();
        assertThat(prometheus).contains("http_server_requests_seconds_bucket");

        // P01: los percentiles estimados desde buckets nunca superan el maximo observado.
        String summary = mvc.perform(get("/api/monitoring/summary")).andReturn().getResponse().getContentAsString();
        double maxMs = ((Number) JsonPath.read(summary, "$.http.maxMs")).doubleValue();
        assertThat(((Number) JsonPath.read(summary, "$.http.p95Ms")).doubleValue()).isLessThanOrEqualTo(maxMs);
        assertThat(((Number) JsonPath.read(summary, "$.http.p99Ms")).doubleValue()).isLessThanOrEqualTo(maxMs);
        // P03: umbral de muestras a partir del cual tasa y p95 son una senal.
        assertThat((Integer) JsonPath.read(summary, "$.http.minSamples")).isEqualTo(20);
    }

    /** P04: un rechazo de negocio (4xx) no se mezcla con los fallos del servidor (5xx). */
    @Test
    void rejectionsAndServerFailuresAreReportedSeparately() throws Exception {
        postJson("/api/transactions/withdrawals", "{\"accountNumber\":\"1000000002\",\"amount\":999999999}")
                .andExpect(status().isUnprocessableContent());

        mvc.perform(get("/api/monitoring/summary"))
                .andExpect(jsonPath("$.transactions.rejected.WITHDRAWAL").value(greaterThan(0)))
                .andExpect(jsonPath("$.transactions.failed.WITHDRAWAL").value(0))
                .andExpect(jsonPath("$.transactions.rejectionReasons.INSUFFICIENT_FUNDS").value(greaterThan(0)))
                .andExpect(jsonPath("$.transactions.failureReasons.INSUFFICIENT_FUNDS").doesNotExist());
    }

    /**
     * Tarjetas que antes median otra cosa: SLI solo con 5xx (los 4xx aparte), p95 por operacion en
     * lugar de la media acumulada, espera por conexion del pool y heap vivo tras GC.
     */
    @Test
    void summaryReportsWindowedSliPercentilesAndResourceSignals() throws Exception {
        postJson("/api/transactions/deposits", "{\"accountNumber\":\"1000000001\",\"amount\":1}")
                .andExpect(status().isCreated());
        mvc.perform(get("/api/transactions/history/0000000000")).andExpect(status().isNotFound());

        mvc.perform(get("/api/monitoring/summary"))
                .andExpect(jsonPath("$.http.windowClientErrors").value(greaterThan(0)))
                .andExpect(jsonPath("$.http.windowServerErrors").value(0))
                .andExpect(jsonPath("$.transactions.p95ExecutionMs.DEPOSIT").value(greaterThan(0.0)))
                .andExpect(jsonPath("$.transactions.windowCount.DEPOSIT").value(greaterThan(0)))
                .andExpect(jsonPath("$.transactions.avgExecutionMs.DEPOSIT").value(greaterThan(0.0)))
                .andExpect(jsonPath("$.database.acquireP95Ms").value(notNullValue()))
                .andExpect(jsonPath("$.jvm.liveAfterGcMb").value(notNullValue()));
        String prometheus = mvc.perform(get("/actuator/prometheus")).andReturn().getResponse().getContentAsString();
        assertThat(prometheus).contains("banking_transaction_seconds_bucket", "hikaricp_connections_acquire_seconds_bucket");
    }

    /** A3: el 404 de una traza que no esta en memoria no cuenta como error ni genera WARN. */
    @Test
    void missingTraceIsA404WithoutErrorMetricOrWarning() throws Exception {
        String unknown = "0123456789abcdef0123456789abcdef";
        long notFoundBefore = notFoundErrors();
        mvc.perform(get("/api/monitoring/traces/" + unknown))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("RESOURCE_NOT_FOUND"));
        assertThat(notFoundErrors()).isEqualTo(notFoundBefore);
        mvc.perform(get("/api/monitoring/logs").param("level", "WARN").param("q", "/api/monitoring/traces"))
                .andExpect(jsonPath("$.matched").value(0));
    }

    private long notFoundErrors() throws Exception {
        String body = mvc.perform(get("/api/monitoring/summary")).andReturn().getResponse().getContentAsString();
        java.util.Map<String, Object> errors = JsonPath.read(body, "$.errorsByCode");
        Object value = errors.get("404 RESOURCE_NOT_FOUND");
        return value == null ? 0 : ((Number) value).longValue();
    }

    /** El escenario de demostracion no existe sin el perfil local. */
    @Test
    void demoScenarioIsDisabledByDefault() throws Exception {
        int status = mvc.perform(post("/api/demo/lock-conflict")).andReturn().getResponse().getStatus();
        assertThat(status).isIn(404, 405);
    }

    @Test
    void operationalEndpointsAreReachable() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/transactions/transfers']").exists())
                .andExpect(jsonPath("$.paths['/api/exchange/convert']").exists());
        mvc.perform(get("/index.html")).andExpect(status().isOk());
    }
}
