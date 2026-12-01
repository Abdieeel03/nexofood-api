-- Migración incremental: Comprobantes PDF (Boleta B001 / Factura F001 / Nota de Pedido)
-- y caché de consultas RUC/DNI.

ALTER TABLE tenants
    ADD COLUMN IF NOT EXISTS business_name  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS fiscal_address VARCHAR(255),
    ADD COLUMN IF NOT EXISTS ruc_status     VARCHAR(30),
    ADD COLUMN IF NOT EXISTS ruc_condition  VARCHAR(30),
    ADD COLUMN IF NOT EXISTS allow_invoice  BOOLEAN NOT NULL DEFAULT TRUE;

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS billing_type          VARCHAR(20),
    ADD COLUMN IF NOT EXISTS dni                   VARCHAR(20),
    ADD COLUMN IF NOT EXISTS customer_billing_name VARCHAR(255),
    ADD COLUMN IF NOT EXISTS business_name         VARCHAR(255),
    ADD COLUMN IF NOT EXISTS fiscal_address        VARCHAR(255),
    ADD COLUMN IF NOT EXISTS receipt_series        VARCHAR(4),
    ADD COLUMN IF NOT EXISTS receipt_correlative   INTEGER,
    ADD COLUMN IF NOT EXISTS receipt_number        VARCHAR(20),
    ADD COLUMN IF NOT EXISTS receipt_issued_at     TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS issuer_ruc            VARCHAR(20),
    ADD COLUMN IF NOT EXISTS issuer_business_name  VARCHAR(255),
    ADD COLUMN IF NOT EXISTS issuer_fiscal_address VARCHAR(255);

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_constraint WHERE conname = 'chk_orders_billing_type'
    ) THEN
        ALTER TABLE orders
            ADD CONSTRAINT chk_orders_billing_type CHECK (billing_type IN ('BOLETA', 'FACTURA'));
    END IF;
END $$;

CREATE UNIQUE INDEX IF NOT EXISTS uk_orders_tenant_receipt_number
    ON orders(tenant_id, receipt_number)
    WHERE receipt_number IS NOT NULL;

CREATE TABLE IF NOT EXISTS document_lookup_cache (
    document_type   VARCHAR(10)  NOT NULL,
    document_number VARCHAR(15)  NOT NULL,
    full_name       VARCHAR(255) NOT NULL,
    fiscal_address  VARCHAR(255),
    status          VARCHAR(30),
    condition       VARCHAR(30),
    expires_at      TIMESTAMPTZ  NOT NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (document_type, document_number)
);

CREATE TABLE IF NOT EXISTS tenant_receipt_counters (
    tenant_id        UUID        NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    billing_type     VARCHAR(20) NOT NULL
        CONSTRAINT chk_receipt_counter_billing_type CHECK (billing_type IN ('BOLETA', 'FACTURA')),
    series           VARCHAR(4)  NOT NULL,
    last_correlative INTEGER     NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, billing_type)
);

ALTER TABLE tenant_receipt_counters ENABLE ROW LEVEL SECURITY;
ALTER TABLE tenant_receipt_counters FORCE ROW LEVEL SECURITY;

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM pg_policies WHERE tablename = 'tenant_receipt_counters' AND policyname = 'tenant_isolation'
    ) THEN
        CREATE POLICY tenant_isolation ON tenant_receipt_counters
            USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));
    END IF;
END $$;
