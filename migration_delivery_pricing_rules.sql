-- Migración incremental: Reglas de precio de delivery por restaurante
-- (monto mínimo para envío gratis y tarifa máxima de envío).

ALTER TABLE tenants
    ADD COLUMN IF NOT EXISTS free_delivery_min_subtotal NUMERIC(10, 2),
    ADD COLUMN IF NOT EXISTS max_delivery_fee NUMERIC(10, 2);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_tenants_free_delivery_min_subtotal'
          AND conrelid = 'public.tenants'::regclass
    ) THEN
        ALTER TABLE tenants
            ADD CONSTRAINT chk_tenants_free_delivery_min_subtotal
            CHECK (free_delivery_min_subtotal IS NULL OR free_delivery_min_subtotal > 0);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint
        WHERE conname = 'chk_tenants_max_delivery_fee'
          AND conrelid = 'public.tenants'::regclass
    ) THEN
        ALTER TABLE tenants
            ADD CONSTRAINT chk_tenants_max_delivery_fee
            CHECK (max_delivery_fee IS NULL OR max_delivery_fee >= 0);
    END IF;
END $$;
