-- Cuentas semilla. Sin endpoints de clientes ni de cuentas, las cuentas se crean aqui.
-- Todos los saldos estan en COP (moneda unica del sistema).

-- Cuentas de demostracion
INSERT INTO accounts (account_number, balance, status) VALUES
    ('1000000001',  5000000.00, 'ACTIVE'),
    ('1000000002', 10000000.00, 'ACTIVE'),
    ('2000000001', 12000000.00, 'ACTIVE'),
    ('3000000001', 25000000.00, 'ACTIVE'),
    ('3000000002',        0.00, 'BLOCKED');

-- Cuentas para la prueba de carga (loadtest/LoadTest.java y loadtest/jmeter/): 9000000001..9000000020,
-- con saldos altos para que los retiros y transferencias no agoten los fondos durante la prueba.
INSERT INTO accounts (account_number, balance, status) VALUES
    ('9000000001', 4000000000.00, 'ACTIVE'),
    ('9000000002', 4000000000.00, 'ACTIVE'),
    ('9000000003', 4000000000.00, 'ACTIVE'),
    ('9000000004', 4000000000.00, 'ACTIVE'),
    ('9000000005', 4000000000.00, 'ACTIVE'),
    ('9000000006', 4000000000.00, 'ACTIVE'),
    ('9000000007', 4000000000.00, 'ACTIVE'),
    ('9000000008', 4000000000.00, 'ACTIVE'),
    ('9000000009', 4000000000.00, 'ACTIVE'),
    ('9000000010', 4000000000.00, 'ACTIVE'),
    ('9000000011', 4000000000.00, 'ACTIVE'),
    ('9000000012', 4000000000.00, 'ACTIVE'),
    ('9000000013', 4000000000.00, 'ACTIVE'),
    ('9000000014', 4000000000.00, 'ACTIVE'),
    ('9000000015', 4000000000.00, 'ACTIVE'),
    ('9000000016', 4000000000.00, 'ACTIVE'),
    ('9000000017', 4000000000.00, 'ACTIVE'),
    ('9000000018', 4000000000.00, 'ACTIVE'),
    ('9000000019', 4000000000.00, 'ACTIVE'),
    ('9000000020', 4000000000.00, 'ACTIVE');

-- Cuenta reservada para el escenario determinista POST /api/demo/lock-conflict (docs/demo-runbook.md).
-- Solo la usa ese endpoint, asi el conflicto de bloqueo no interfiere con el resto de cuentas.
INSERT INTO accounts (account_number, balance, status) VALUES
    ('DEMO-LOCK-001', 1000000.00, 'ACTIVE');
