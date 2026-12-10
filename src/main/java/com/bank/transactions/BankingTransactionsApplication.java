package com.bank.transactions;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
// Sin esto Spring Boot no autoconfigura el TaskScheduler que usa MetricsSampler y el dashboard
// se queda sin series temporales.
@EnableScheduling
public class BankingTransactionsApplication {

    public static void main(String[] args) {
        SpringApplication.run(BankingTransactionsApplication.class, args);
    }
}
