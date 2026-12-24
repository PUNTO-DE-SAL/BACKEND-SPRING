-- La separación entregada de un cliente se cobra como un pedido sin mesa.
-- revision aumenta al editar el pedido: evita que dos personas se pisen los cambios.
ALTER TABLE orders
    ADD COLUMN separacion_id BIGINT UNIQUE REFERENCES separacion (id),
    ADD COLUMN customer_name VARCHAR(255),
    ADD COLUMN revision      INTEGER NOT NULL DEFAULT 0;

-- Tipo del producto al venderlo: cambiar su categoría no altera las ventas ya hechas.
ALTER TABLE product_order ADD COLUMN product_type VARCHAR(255);
UPDATE product_order po SET product_type = pt.name
FROM product p JOIN product_type pt ON pt.id = p.product_type_id
WHERE p.id = po.product_id;

-- Insumos que descontó cada línea, para devolver los mismos aunque la receta cambie.
-- inventory_id va sin clave foránea: un insumo eliminado no debe impedir cancelar.
CREATE TABLE product_order_stock (
    product_order_id BIGINT         NOT NULL REFERENCES product_order (id) ON DELETE CASCADE,
    inventory_id     BIGINT         NOT NULL,
    quantity         DECIMAL(15, 6) NOT NULL,
    unit_of_measure  VARCHAR(50)    NOT NULL,
    PRIMARY KEY (product_order_id, inventory_id)
);
CREATE TABLE separacion_item_stock (
    separacion_item_id BIGINT         NOT NULL REFERENCES separacion_item (id) ON DELETE CASCADE,
    inventory_id       BIGINT         NOT NULL,
    quantity           DECIMAL(15, 6) NOT NULL,
    unit_of_measure    VARCHAR(50)    NOT NULL,
    PRIMARY KEY (separacion_item_id, inventory_id)
);

-- Las separaciones nuevas descuentan los insumos al crearse; las anteriores, al entregarse.
ALTER TABLE separacion
    ADD COLUMN stock_deducted BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN credits        INTEGER NOT NULL DEFAULT 0;
-- Las que ya estaban creadas se acordaron con la regla anterior: un crédito cada una.
UPDATE separacion SET credits = 1 WHERE pensionista_id IS NOT NULL;
ALTER TABLE pensionista_consumo ADD COLUMN credits INTEGER NOT NULL DEFAULT 1;
