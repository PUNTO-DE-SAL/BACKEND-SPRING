-- V24: flujo PENDING -> PREPARING -> READY -> DELIVERED -> PAID; desaparece COMPLETED

ALTER TABLE orders ADD COLUMN cancel_reason VARCHAR(200);
ALTER TABLE orders ADD COLUMN cancelled_by  VARCHAR(255);
ALTER TABLE orders ADD COLUMN cancelled_at  TIMESTAMP(6);

-- Con un pago confirmado el pedido está pagado, aunque se hubiera cerrado con el botón "Completar"
UPDATE orders o
SET paid = TRUE, paid_at = COALESCE(o.paid_at, p.paid_at)
FROM payments p
WHERE p.order_id = o.id AND p.state = 'paid' AND o.order_status = 'COMPLETED' AND NOT o.paid;

-- Lo cerrado sin cobrar queda entregado y por cobrar
UPDATE product_order SET served_quantity = quantity
WHERE order_id IN (SELECT id FROM orders WHERE order_status = 'COMPLETED');

UPDATE orders
SET order_status = CASE WHEN paid THEN 'PAID' ELSE 'DELIVERED' END
WHERE order_status = 'COMPLETED';

-- Un pedido abierto ocupa su mesa
UPDATE tables SET status = 'OCCUPIED'
WHERE id IN (SELECT table_id FROM orders WHERE order_status IN ('PENDING', 'PREPARING', 'READY', 'DELIVERED'));
