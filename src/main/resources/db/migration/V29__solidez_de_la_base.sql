-- Las conexiones traen límites de tiempo (application.properties); una migración puede tardar más.
SET LOCAL statement_timeout = 0;
SET LOCAL lock_timeout = '30s';

-- 1. La respuesta de la pasarela se guardaba como objeto grande y la columna solo tenía su número:
--    un respaldo sin esos objetos dejaba Pagos con errores. Ahora el texto va en la columna.
CREATE TEMP TABLE converted_responses ON COMMIT DROP AS
SELECT p.id, m.oid AS object_id
FROM payments p JOIN pg_largeobject_metadata m ON m.oid::text = p.raw_response;

UPDATE payments p SET raw_response = convert_from(lo_get(c.object_id), 'UTF8')
FROM converted_responses c WHERE c.id = p.id;

-- Cada borrado ocupa un bloqueo: con muchos se dejan, no estorban.
DO $$
BEGIN
    IF (SELECT count(*) FROM converted_responses) <= 2000 THEN
        PERFORM lo_unlink(object_id) FROM (SELECT DISTINCT object_id FROM converted_responses) o;
    ELSE
        RAISE WARNING 'Objetos grandes ya convertidos sin borrar: quitarlos después con lo_unlink, por lotes';
    END IF;
END $$;

-- 2. Importes exactos, a céntimos, como en el resto de tablas.
ALTER TABLE orders ALTER COLUMN total_price TYPE NUMERIC(10, 2) USING round(total_price::numeric, 2);
ALTER TABLE product_order
    ALTER COLUMN unit_price TYPE NUMERIC(10, 2) USING round(unit_price::numeric, 2),
    ALTER COLUMN subtotal TYPE NUMERIC(10, 2) USING round(subtotal::numeric, 2);
ALTER TABLE product ALTER COLUMN price TYPE NUMERIC(10, 2) USING round(price::numeric, 2);
ALTER TABLE employees ALTER COLUMN salary TYPE NUMERIC(10, 2) USING round(salary::numeric, 2);

-- 3. Índices de los listados y reportes que crecen con las ventas.
CREATE INDEX idx_orders_created_at ON orders (created_at);
CREATE INDEX idx_orders_status_created_at ON orders (order_status, created_at);
CREATE INDEX idx_orders_paid_at ON orders (paid_at) WHERE paid_at IS NOT NULL;
CREATE INDEX idx_payments_created_at ON payments (created_at);
CREATE INDEX idx_payments_paid_at ON payments (paid_at);
CREATE INDEX idx_vouchers_payment_id ON vouchers (payment_id);
CREATE INDEX idx_vouchers_issued_at ON vouchers (issued_at);

-- Repetidos: ya los cubre el índice de su restricción única.
DROP INDEX IF EXISTS idx_payments_order_id;
DROP INDEX IF EXISTS idx_user_email;
DROP INDEX IF EXISTS idx_cash_shift_status;
DROP INDEX IF EXISTS idx_tables_number;

-- 4. Únicos que hasta ahora solo comprobaba la aplicación. Si ya hubiera repetidos, el índice
--    se omite con un aviso en el log: el sistema debe poder arrancar para corregirlos.
DO $$
DECLARE
    rule RECORD;
BEGIN
    FOR rule IN SELECT * FROM (VALUES
        ('uq_orders_open_table', 'orders (table_id) WHERE order_status IN (''PENDING'', ''PREPARING'', ''READY'', ''DELIVERED'')'),
        ('uq_customers_document', 'customers (document_number) WHERE document_number <> '''''),
        ('uq_product_inventory_item', 'product_inventory (product_id, inventory_id)'),
        ('uq_pensionista_consumo_separacion', 'pensionista_consumo (separacion_id)')
    ) AS rules (name, definition)
    LOOP
        BEGIN
            EXECUTE 'CREATE UNIQUE INDEX ' || rule.name || ' ON ' || rule.definition;
        EXCEPTION WHEN unique_violation THEN
            RAISE WARNING 'No se creó %: hay registros repetidos', rule.name;
        END;
    END LOOP;
END $$;

-- 5. Valores imposibles. NOT VALID: rige para lo nuevo sin exigir que lo antiguo cumpla.
ALTER TABLE inventory ADD CONSTRAINT inventory_quantity_check CHECK (quantity >= 0) NOT VALID;
ALTER TABLE product_inventory ADD CONSTRAINT product_inventory_quantity_check CHECK (quantity > 0) NOT VALID;
ALTER TABLE product_order ADD CONSTRAINT product_order_quantity_check CHECK (quantity > 0) NOT VALID;
ALTER TABLE separacion_item ADD CONSTRAINT separacion_item_quantity_check CHECK (quantity > 0) NOT VALID;
ALTER TABLE pensionista ADD CONSTRAINT pensionista_credits_check CHECK (credits_remaining >= 0) NOT VALID;
ALTER TABLE orders ADD CONSTRAINT orders_status_check
    CHECK (order_status IN ('PENDING', 'PREPARING', 'READY', 'DELIVERED', 'PAID', 'CANCELLED')) NOT VALID;
ALTER TABLE separacion ADD CONSTRAINT separacion_status_check
    CHECK (status IN ('PENDIENTE', 'LISTA', 'ENTREGADA', 'CANCELADA')) NOT VALID;
ALTER TABLE vouchers ADD CONSTRAINT vouchers_status_check
    CHECK (status IN ('PENDING', 'SENT', 'ACCEPTED', 'REJECTED', 'VOIDING', 'VOIDED')) NOT VALID;
ALTER TABLE cash_shift ADD CONSTRAINT cash_shift_status_check CHECK (status IN ('OPEN', 'CLOSED')) NOT VALID;
ALTER TABLE tables ADD CONSTRAINT tables_status_check
    CHECK (status IN ('OCCUPIED', 'AVAILABLE', 'RESERVED')) NOT VALID;

-- 6. product_order.status y order_employee.minutes_spent nunca se actualizaron. La aplicación ya no
--    las usa; se conservan, con su valor por defecto, y se podrán quitar en otra migración.
COMMENT ON COLUMN product_order.status IS 'Sin uso desde V29';
COMMENT ON COLUMN order_employee.minutes_spent IS 'Sin uso desde V29';
