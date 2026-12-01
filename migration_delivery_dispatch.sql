-- Migración incremental: Estados de delivery, disponibilidad del repartidor,
-- cola de ofertas de reparto y gestión de despacho manual.

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS delivery_status VARCHAR(40),
    ADD COLUMN IF NOT EXISTS arrived_at_store_at TIMESTAMPTZ;

UPDATE orders
SET delivery_status = 'NO_REPARTO'
WHERE delivery_status IS NULL
  AND delivery_type IN ('TAKEAWAY', 'DINE_IN');

UPDATE orders
SET delivery_status = CASE status
    WHEN 'ENTREGADO' THEN 'ENTREGADO'
    WHEN 'EN_CAMINO' THEN 'EN_CAMINO'
    WHEN 'LISTO_PARA_ENTREGA' THEN 'ESPERANDO_REPARTIDOR'
    ELSE 'PENDIENTE_ASIGNACION'
END
WHERE delivery_status IS NULL
  AND delivery_type = 'DELIVERY';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_delivery_status'
    ) THEN
        ALTER TABLE orders
            ADD CONSTRAINT chk_orders_delivery_status CHECK (
                delivery_status IN (
                    'NO_REPARTO',
                    'PENDIENTE_ASIGNACION',
                    'ESPERANDO_REPARTIDOR',
                    'REPARTIDOR_LLEGO',
                    'EN_CAMINO',
                    'ENTREGADO'
                )
            );
    END IF;
END $$;

ALTER TABLE tenant_members
    ADD COLUMN IF NOT EXISTS is_available BOOLEAN DEFAULT TRUE,
    ADD COLUMN IF NOT EXISTS last_known_location geometry(Point, 4326),
    ADD COLUMN IF NOT EXISTS last_location_at TIMESTAMPTZ;

UPDATE tenant_members
SET is_available = TRUE
WHERE is_available IS NULL;

CREATE TABLE IF NOT EXISTS delivery_offers (
    id                   UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id            UUID         NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    order_id             UUID         NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    driver_id            UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status               VARCHAR(30)  NOT NULL DEFAULT 'PENDING'
        CONSTRAINT chk_delivery_offers_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'CANCELLED')),
    distance_to_store_km NUMERIC(6,2),
    responded_at         TIMESTAMPTZ,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_orders_tenant_driver_status
    ON orders (tenant_id, delivery_staff_id, status);

CREATE INDEX IF NOT EXISTS idx_delivery_offers_tenant_driver_status
    ON delivery_offers (tenant_id, driver_id, status);

CREATE INDEX IF NOT EXISTS idx_delivery_offers_order_status
    ON delivery_offers (order_id, status);

ALTER TABLE delivery_offers ENABLE ROW LEVEL SECURITY;
ALTER TABLE delivery_offers FORCE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies WHERE tablename = 'delivery_offers' AND policyname = 'tenant_isolation'
    ) THEN
        CREATE POLICY tenant_isolation ON delivery_offers
            USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));
    END IF;

    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'nexofood_app') THEN
        GRANT SELECT, INSERT, UPDATE, DELETE ON delivery_offers TO nexofood_app;
    END IF;
END $$;
