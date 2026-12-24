-- V22: cobros sin cliente y un solo turno de caja abierto a la vez

-- En efectivo el cliente es opcional
ALTER TABLE payments ALTER COLUMN customer_id DROP NOT NULL;

-- Impide que dos aperturas simultáneas dejen dos turnos abiertos
CREATE UNIQUE INDEX uq_cash_shift_open ON cash_shift (status) WHERE status = 'OPEN';
