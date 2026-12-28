-- Un plato marcado se vende sin descontar insumos ni bloquearse por ellos.
-- Su receta, si tenía, se conserva para cuando se desmarque.
ALTER TABLE product
    ADD COLUMN without_recipe BOOLEAN NOT NULL DEFAULT FALSE;
