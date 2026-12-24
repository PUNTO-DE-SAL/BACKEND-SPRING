-- V23: QR propio de Yape y de Plin para cobrar sin pasarela
CREATE TABLE wallet_qr (
    payment_type VARCHAR(50) PRIMARY KEY CHECK (payment_type IN ('YAPE', 'PLIN')),
    image        TEXT        NOT NULL,
    updated_at   TIMESTAMP   NOT NULL
);
