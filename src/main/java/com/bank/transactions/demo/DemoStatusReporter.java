package com.bank.transactions.demo;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Dice al arrancar si la demo de bloqueo esta activa. Sin esto, arrancar sin el perfil {@code local}
 * solo se nota cuando {@code POST /api/demo/lock-conflict} responde 404.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DemoStatusReporter {

    private final ApplicationContext context;

    @EventListener(ApplicationReadyEvent.class)
    void report() {
        if (context.getBeanNamesForType(DemoScenarioController.class).length > 0) {
            log.info("Demo scenario ENABLED: POST /api/demo/lock-conflict answers 503 ACCOUNT_LOCKED");
        } else {
            log.info("Demo scenario DISABLED: start with profile 'local' to enable POST /api/demo/lock-conflict");
        }
    }
}
