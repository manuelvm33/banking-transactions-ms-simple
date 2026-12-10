-- Esquema compatible con MySQL 8 (y con H2 en MODE=MySQL).
-- Version simplificada: solo las tablas que necesitan las operaciones de transacciones.
--
-- Moneda unica: todas las cuentas y todos los importes estan en pesos colombianos (COP), por
-- eso no hay columnas de divisa ni de tasa de cambio. La conversion a USD/EUR es solo
-- informativa y no se guarda (ver GET /api/exchange/convert).

CREATE TABLE IF NOT EXISTS accounts (
    id              BIGINT         NOT NULL AUTO_INCREMENT,
    account_number  VARCHAR(20)    NOT NULL,
    balance         DECIMAL(19, 2) NOT NULL DEFAULT 0,
    status          VARCHAR(20)    NOT NULL,
    version         BIGINT         NOT NULL DEFAULT 0,
    created_at      TIMESTAMP(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      TIMESTAMP(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT pk_accounts PRIMARY KEY (id),
    CONSTRAINT uk_accounts_number UNIQUE (account_number),
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);

-- Una fila por operacion. Deposito: solo destino. Retiro: solo origen. Transferencia: ambos.
-- El importe es el mismo para ambos lados (misma moneda); cada lado guarda su saldo resultante.
CREATE TABLE IF NOT EXISTS bank_transactions (
    id                    BIGINT         NOT NULL AUTO_INCREMENT,
    reference             VARCHAR(36)    NOT NULL,
    type                  VARCHAR(20)    NOT NULL,
    status                VARCHAR(20)    NOT NULL,
    source_account_id     BIGINT,
    target_account_id     BIGINT,
    amount                DECIMAL(19, 2) NOT NULL,
    source_balance_after  DECIMAL(19, 2),
    target_balance_after  DECIMAL(19, 2),
    description           VARCHAR(255),
    correlation_id        VARCHAR(64),
    trace_id              VARCHAR(32),
    created_at            TIMESTAMP(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT pk_bank_transactions PRIMARY KEY (id),
    CONSTRAINT uk_bank_transactions_reference UNIQUE (reference),
    CONSTRAINT ck_bank_transactions_amount CHECK (amount > 0),
    CONSTRAINT fk_bank_transactions_source FOREIGN KEY (source_account_id) REFERENCES accounts (id),
    CONSTRAINT fk_bank_transactions_target FOREIGN KEY (target_account_id) REFERENCES accounts (id)
);

-- Indices del historial: se filtra por cuenta y se ordena por fecha.
CREATE INDEX IF NOT EXISTS ix_bank_transactions_source_created ON bank_transactions (source_account_id, created_at);
CREATE INDEX IF NOT EXISTS ix_bank_transactions_target_created ON bank_transactions (target_account_id, created_at);
