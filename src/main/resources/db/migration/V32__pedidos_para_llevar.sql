-- Un pedido sin mesa ni separación es para llevar. Solo puede haber uno abierto por nombre: dos envíos
-- a la vez no crean dos pedidos. Si ya hubiera repetidos se omite con un aviso, como en V29.
DO $$
BEGIN
    CREATE UNIQUE INDEX uq_orders_open_takeaway ON orders (lower(customer_name))
        WHERE table_id IS NULL AND separacion_id IS NULL
          AND order_status IN ('PENDING', 'PREPARING', 'READY', 'DELIVERED');
EXCEPTION WHEN unique_violation THEN
    RAISE WARNING 'No se creó uq_orders_open_takeaway: hay registros repetidos';
END $$;
