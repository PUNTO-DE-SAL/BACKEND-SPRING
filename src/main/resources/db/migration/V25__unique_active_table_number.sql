-- Dos mesas en uso no pueden compartir número. Una mesa retirada (is_active = false)
-- conserva el suyo para el historial, y ese número se puede volver a usar.
CREATE UNIQUE INDEX uq_tables_active_number ON tables (number) WHERE is_active;
