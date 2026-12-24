-- Un comprobante se registra antes de enviarlo, para no perder ni repetir su número.
ALTER TABLE vouchers
    ADD COLUMN status             VARCHAR(20)  NOT NULL DEFAULT 'SENT',
    ADD COLUMN sunat_message      VARCHAR(500),
    ADD COLUMN void_reason        VARCHAR(100),
    ADD COLUMN cdr_url            VARCHAR(1000),
    ADD COLUMN customer_doc_type  VARCHAR(1)   NOT NULL DEFAULT '-',
    ADD COLUMN customer_document  VARCHAR(15),
    ADD COLUMN customer_name      VARCHAR(100),
    ADD COLUMN customer_address   VARCHAR(100),
    ADD COLUMN customer_email     VARCHAR(250);

-- Un comprobante anulado o rechazado se conserva y permite emitir otro por el mismo pago.
ALTER TABLE vouchers DROP CONSTRAINT IF EXISTS vouchers_payment_id_key;
CREATE UNIQUE INDEX uq_vouchers_active_payment ON vouchers (payment_id)
    WHERE status NOT IN ('REJECTED', 'VOIDED');

-- Borrar el pago no borra el historial de comprobantes.
ALTER TABLE vouchers DROP CONSTRAINT fk_vouchers_payment;
ALTER TABLE vouchers ADD CONSTRAINT fk_vouchers_payment
    FOREIGN KEY (payment_id) REFERENCES payments (id) ON DELETE SET NULL ON UPDATE CASCADE;

-- La unicidad se exige desde aquí: los comprobantes anteriores podrían repetir número.
ALTER TABLE vouchers ADD COLUMN reserved BOOLEAN NOT NULL DEFAULT FALSE;
CREATE UNIQUE INDEX uq_vouchers_series_number ON vouchers (series, number) WHERE reserved;
CREATE INDEX idx_vouchers_status ON vouchers (status);
