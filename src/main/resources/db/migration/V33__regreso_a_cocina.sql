-- Un pedido listo o entregado al que le agregan platos vuelve a cocina: desde entonces espera su turno.
ALTER TABLE orders ADD COLUMN returned_to_kitchen_at TIMESTAMP(6);
