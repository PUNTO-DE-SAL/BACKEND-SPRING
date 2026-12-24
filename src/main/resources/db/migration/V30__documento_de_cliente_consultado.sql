-- El DNI o RUC se puede escribir a mano (Clientes, Separaciones), pero en los pagos y
-- comprobantes solo vale el que se consultó en RENIEC o SUNAT. Los ya guardados se
-- consultan la primera vez que se usen al cobrar.
ALTER TABLE customers ADD COLUMN document_verified BOOLEAN NOT NULL DEFAULT FALSE;
