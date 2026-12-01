-- Migración incremental: Rol MESERO y número de mesa (table_number) en pedidos

ALTER TABLE tenant_members
    DROP CONSTRAINT IF EXISTS chk_tenant_members_role;

ALTER TABLE tenant_members
    ADD CONSTRAINT chk_tenant_members_role
        CHECK (role IN ('OWNER', 'ADMIN', 'COCINERO', 'REPARTIDOR', 'MESERO'));

ALTER TABLE tenant_invitations
    DROP CONSTRAINT IF EXISTS chk_tenant_invitations_role;

ALTER TABLE tenant_invitations
    ADD CONSTRAINT chk_tenant_invitations_role
        CHECK (role IN ('OWNER', 'ADMIN', 'COCINERO', 'REPARTIDOR', 'MESERO'));

ALTER TABLE orders
    ADD COLUMN IF NOT EXISTS table_number VARCHAR(30);

CREATE INDEX IF NOT EXISTS idx_orders_tenant_delivery_type_status
    ON orders (tenant_id, delivery_type, status);
