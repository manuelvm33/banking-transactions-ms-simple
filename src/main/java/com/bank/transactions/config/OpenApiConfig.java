package com.bank.transactions.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI bankingOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Banking Transactions Microservice (simplified)")
                        .version("v1")
                        .description("""
                                Deposits, withdrawals, transfers and history. Single currency: every account
                                and amount is in COP. No authentication.

                                GET /api/exchange/convert converts a COP amount to USD or EUR for information
                                only, using fixed rates from the configuration.

                                Seed accounts: 1000000001, 1000000002, 2000000001, 3000000001,
                                3000000002 (blocked) and 9000000001..9000000020 (load test).

                                Every response carries X-Correlation-Id, X-Request-Id and X-Trace-Id.
                                """));
    }
}
