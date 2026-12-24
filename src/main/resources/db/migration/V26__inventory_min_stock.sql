-- Se avisa cuando la cantidad llega a este mínimo, en la misma unidad del insumo.
-- Con 0 el aviso aparece solo al agotarse.
ALTER TABLE inventory
    ADD COLUMN min_stock DECIMAL(15, 6) NOT NULL DEFAULT 0 CHECK (min_stock >= 0);
