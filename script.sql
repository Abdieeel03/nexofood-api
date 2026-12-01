-- ==============================================================================
-- NEXOFOOD API - PostgreSQL Database Schema Script (script.sql)
-- Based on JPA Entities and Domain Architecture (Java 21 / Spring Boot 4)
-- All security, referential integrity, multi-tenant isolation, and 3NF
-- normalization improvements are applied directly inline within each module.
-- ==============================================================================

-- ------------------------------------------------------------------------------
-- 1. EXTENSIONS
-- ------------------------------------------------------------------------------
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";
CREATE EXTENSION IF NOT EXISTS "pgcrypto";
CREATE EXTENSION IF NOT EXISTS "postgis";

-- ------------------------------------------------------------------------------
-- 2. DROP EXISTING TABLES & FUNCTIONS (Reverse Dependency Order)
-- ------------------------------------------------------------------------------
DROP TABLE IF EXISTS tenant_expenses CASCADE;
DROP TABLE IF EXISTS notifications CASCADE;
DROP TABLE IF EXISTS payments CASCADE;
DROP TABLE IF EXISTS order_items CASCADE;
DROP TABLE IF EXISTS orders CASCADE;
DROP TABLE IF EXISTS cart_items CASCADE;
DROP TABLE IF EXISTS carts CASCADE;
DROP TABLE IF EXISTS product_stock_entries CASCADE;
DROP TABLE IF EXISTS product_stock CASCADE;
DROP TABLE IF EXISTS product_prices CASCADE;
DROP TABLE IF EXISTS products CASCADE;
DROP TABLE IF EXISTS taxes CASCADE;
DROP TABLE IF EXISTS categories CASCADE;
DROP TABLE IF EXISTS tenant_customers CASCADE;
DROP TABLE IF EXISTS tenant_invitations CASCADE;
DROP TABLE IF EXISTS tenant_members CASCADE;
DROP TABLE IF EXISTS tenants CASCADE;
DROP TABLE IF EXISTS subscription_payments CASCADE;
DROP TABLE IF EXISTS subscriptions CASCADE;
DROP TABLE IF EXISTS subscription_plans CASCADE;
DROP TABLE IF EXISTS refresh_tokens CASCADE;
DROP TABLE IF EXISTS customer_addresses CASCADE;
DROP TABLE IF EXISTS users CASCADE;

DROP FUNCTION IF EXISTS update_updated_at_column CASCADE;
DROP FUNCTION IF EXISTS update_cart_total CASCADE;
DROP FUNCTION IF EXISTS sync_tenant_customer_stats CASCADE;

-- ------------------------------------------------------------------------------
-- 3. SHARED AUDIT TRIGGER FUNCTION: updated_at
-- ------------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION update_updated_at_column()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- ==============================================================================
-- 4. MODULE: IDENTITY
-- ==============================================================================

-- Table: users
CREATE TABLE users (
    id            UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    full_name     VARCHAR(150) NOT NULL,
    phone         VARCHAR(20),
    system_role   VARCHAR(50)  NOT NULL DEFAULT 'USER'
        CONSTRAINT chk_users_system_role CHECK (system_role IN ('SUPERADMIN', 'USER')),
    is_active             BOOLEAN      NOT NULL DEFAULT TRUE,
    token_version         INTEGER      NOT NULL DEFAULT 0,
    failed_login_attempts INTEGER      NOT NULL DEFAULT 0,
    locked_until          TIMESTAMPTZ,
    -- Soft delete: preserva la identidad e integridad contable sin borrado físico
    deleted_at    TIMESTAMPTZ,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TRIGGER trg_users_updated_at
BEFORE UPDATE ON users
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: customer_addresses
CREATE TABLE customer_addresses (
    id           UUID                   PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID                   NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    title        VARCHAR(50)            DEFAULT 'Casa',
    address_line TEXT                   NOT NULL,
    reference    TEXT,
    location     geometry(Point, 4326)  NOT NULL,
    created_at   TIMESTAMPTZ            NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ            NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_customer_addresses_user_id  ON customer_addresses(user_id);
CREATE INDEX idx_customer_addresses_location ON customer_addresses USING GIST(location);

CREATE TRIGGER trg_customer_addresses_updated_at
BEFORE UPDATE ON customer_addresses
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: refresh_tokens
-- Seguridad: se almacena el hash criptográfico SHA-256 (nunca el token en texto plano).
CREATE TABLE refresh_tokens (
    id          UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    token_hash  VARCHAR(64) NOT NULL UNIQUE,
    user_id     UUID        NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    expiry_date TIMESTAMP   NOT NULL,
    revoked     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_refresh_tokens_user_id   ON refresh_tokens(user_id);
CREATE INDEX idx_refresh_tokens_token_hash ON refresh_tokens(token_hash);

CREATE TRIGGER trg_refresh_tokens_updated_at
BEFORE UPDATE ON refresh_tokens
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- ==============================================================================
-- 5. MODULE: SUBSCRIPTION
-- ==============================================================================

-- Table: subscription_plans
CREATE TABLE subscription_plans (
    id                 UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    name               VARCHAR(100)   NOT NULL,
    price              NUMERIC(10, 2) NOT NULL,
    billing_cycle_days INTEGER        NOT NULL DEFAULT 30,
    trial_days         INTEGER        NOT NULL DEFAULT 0
        CONSTRAINT chk_subscription_plans_trial_days CHECK (trial_days >= 0),
    max_products       INTEGER,
    is_active          BOOLEAN        NOT NULL DEFAULT TRUE,
    created_at         TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at         TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TRIGGER trg_subscription_plans_updated_at
BEFORE UPDATE ON subscription_plans
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: subscriptions
-- ON DELETE RESTRICT en user_id: protege el historial contable y legal de suscripciones.
CREATE TABLE subscriptions (
    id                    UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    plan_id               UUID        NOT NULL REFERENCES subscription_plans(id) ON DELETE RESTRICT,
    user_id               UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    status                VARCHAR(50) NOT NULL DEFAULT 'TRIAL'
        CONSTRAINT chk_subscriptions_status CHECK (status IN ('PENDING', 'TRIAL', 'ACTIVE', 'PAST_DUE', 'CANCELED', 'EXPIRED')),
    start_date            TIMESTAMPTZ NOT NULL,
    end_date              TIMESTAMPTZ NOT NULL,
    mp_preapproval_id     VARCHAR(100),
    mp_preapproval_status VARCHAR(50),
    cancel_at_period_end  BOOLEAN     NOT NULL DEFAULT FALSE,
    trial_used            BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_subscriptions_user_id ON subscriptions(user_id);
CREATE INDEX idx_subscriptions_plan_id ON subscriptions(plan_id);
CREATE UNIQUE INDEX uk_subscriptions_mp_preapproval_id ON subscriptions(mp_preapproval_id)
    WHERE mp_preapproval_id IS NOT NULL;

CREATE TRIGGER trg_subscriptions_updated_at
BEFORE UPDATE ON subscriptions
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: subscription_payments
CREATE TABLE subscription_payments (
    id                        UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    subscription_id           UUID           NOT NULL REFERENCES subscriptions(id) ON DELETE RESTRICT,
    mp_authorized_payment_id  VARCHAR(100)   NOT NULL UNIQUE,
    mp_payment_id             VARCHAR(100),
    status                    VARCHAR(50)    NOT NULL
        CONSTRAINT chk_subscription_payments_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'REFUNDED')),
    amount                    NUMERIC(10, 2) NOT NULL,
    currency                  VARCHAR(3)     NOT NULL DEFAULT 'PEN',
    paid_at                   TIMESTAMPTZ,
    period_end                TIMESTAMPTZ,
    raw_response              JSONB,
    created_at                TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at                TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_subscription_payments_subscription_id ON subscription_payments(subscription_id);

CREATE TRIGGER trg_subscription_payments_updated_at
BEFORE UPDATE ON subscription_payments
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- ==============================================================================
-- 6. MODULE: STORE
-- ==============================================================================

-- Table: tenants
-- Seguridad: credenciales de Mercado Pago almacenadas cifradas en reposo (AES-256-GCM / BYTEA).
CREATE TABLE tenants (
    id                   UUID                  PRIMARY KEY DEFAULT gen_random_uuid(),
    subscription_id      UUID                  NOT NULL UNIQUE REFERENCES subscriptions(id) ON DELETE RESTRICT,
    owner_id             UUID                  NOT NULL UNIQUE REFERENCES users(id) ON DELETE RESTRICT,
    name                 VARCHAR(150)          NOT NULL,
    slug                 VARCHAR(100)          NOT NULL UNIQUE,
    ruc                  VARCHAR(20),
    business_name        VARCHAR(255),
    fiscal_address       VARCHAR(255),
    ruc_status           VARCHAR(30),
    ruc_condition        VARCHAR(30),
    allow_invoice        BOOLEAN               NOT NULL DEFAULT TRUE,
    logo_url             TEXT,
    banner_url           TEXT,
    phone                VARCHAR(20),
    address              TEXT,
    location             geometry(Point, 4326),
    delivery_radius_km         NUMERIC(5, 2)         DEFAULT 5.00,
    default_delivery_fee       NUMERIC(10, 2)        DEFAULT 0.00,
    free_delivery_min_subtotal NUMERIC(10, 2),
    max_delivery_fee           NUMERIC(10, 2),
    mp_access_token_enc  BYTEA,
    mp_public_key_enc    BYTEA,
    mp_refresh_token_enc BYTEA,
    mp_user_id           VARCHAR(100),
    mp_connected_at      TIMESTAMPTZ,
    mp_token_expires_at  TIMESTAMPTZ,
    is_active            BOOLEAN               NOT NULL DEFAULT TRUE,
    opening_time         TIME,
    closing_time         TIME,
    is_open              BOOLEAN               NOT NULL DEFAULT TRUE,
    delivery_enabled     BOOLEAN               NOT NULL DEFAULT TRUE,
    takeaway_enabled     BOOLEAN               NOT NULL DEFAULT TRUE,
    dine_in_enabled      BOOLEAN               NOT NULL DEFAULT TRUE,
    created_at           TIMESTAMPTZ           NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           TIMESTAMPTZ           NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_tenants_at_least_one_modality
        CHECK (delivery_enabled OR takeaway_enabled OR dine_in_enabled),
    CONSTRAINT chk_tenants_free_delivery_min_subtotal
        CHECK (free_delivery_min_subtotal IS NULL OR free_delivery_min_subtotal > 0),
    CONSTRAINT chk_tenants_max_delivery_fee
        CHECK (max_delivery_fee IS NULL OR max_delivery_fee >= 0)
);

CREATE INDEX idx_tenants_slug            ON tenants(slug);
CREATE INDEX idx_tenants_owner_id        ON tenants(owner_id);
CREATE INDEX idx_tenants_subscription_id ON tenants(subscription_id);
CREATE INDEX idx_tenants_location        ON tenants USING GIST(location);

CREATE TRIGGER trg_tenants_updated_at
BEFORE UPDATE ON tenants
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: tenant_members
-- ON DELETE RESTRICT en user_id: preserva trazabilidad de membresías de staff.
CREATE TABLE tenant_members (
    id         UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id  UUID        NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id    UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    role       VARCHAR(50) NOT NULL
        CONSTRAINT chk_tenant_members_role CHECK (role IN ('OWNER', 'ADMIN', 'COCINERO', 'REPARTIDOR', 'MESERO')),
    is_active  BOOLEAN     NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_tenant_members_tenant_user UNIQUE (tenant_id, user_id)
);

CREATE INDEX idx_tenant_members_tenant_id ON tenant_members(tenant_id);
CREATE INDEX idx_tenant_members_user_id   ON tenant_members(user_id);

CREATE TRIGGER trg_tenant_members_updated_at
BEFORE UPDATE ON tenant_members
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE tenant_members ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_members
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Table: tenant_invitations
-- Sin RLS: los usuarios invitados consultan y responden invitaciones a través de múltiples tiendas.
CREATE TABLE tenant_invitations (
    id              UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID         NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    invited_user_id UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    inviter_user_id UUID         REFERENCES users(id) ON DELETE SET NULL,
    invited_email   VARCHAR(255) NOT NULL,
    role            VARCHAR(50)  NOT NULL
        CONSTRAINT chk_tenant_invitations_role CHECK (role IN ('OWNER', 'ADMIN', 'COCINERO', 'REPARTIDOR', 'MESERO')),
    status          VARCHAR(30)  NOT NULL DEFAULT 'PENDING'
        CONSTRAINT chk_tenant_invitations_status CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED')),
    responded_at    TIMESTAMPTZ,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_tenant_invitations_tenant_id       ON tenant_invitations(tenant_id);
CREATE INDEX idx_tenant_invitations_invited_user_id ON tenant_invitations(invited_user_id);
CREATE INDEX idx_tenant_invitations_inviter_user_id ON tenant_invitations(inviter_user_id);
CREATE INDEX idx_tenant_invitations_status          ON tenant_invitations(status);

CREATE TRIGGER trg_tenant_invitations_updated_at
BEFORE UPDATE ON tenant_invitations
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- Table: tenant_customers
-- PK compuesta (tenant_id, user_id): un usuario es cliente de un tenant una sola vez.
-- Las tablas hijas (carts, orders) la referencian mediante FK compuesta (tenant_id, customer_id).
-- ON DELETE RESTRICT en user_id: garantiza que no se elimine en cascada la relación con órdenes.
-- total_orders, first_order_at, last_order_at: desnormalización por rendimiento (Read-Model),
-- mantenida de forma 100% consistente mediante el trigger trg_orders_sync_customer_stats.
CREATE TABLE tenant_customers (
    tenant_id      UUID        NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    user_id        UUID        NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
    loyalty_points INTEGER     NOT NULL DEFAULT 0,
    is_blocked     BOOLEAN     NOT NULL DEFAULT FALSE,
    notes          TEXT,
    total_orders   INTEGER     NOT NULL DEFAULT 0,
    first_order_at TIMESTAMPTZ,
    last_order_at  TIMESTAMPTZ,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, user_id)
);

CREATE INDEX idx_tenant_customers_user_id   ON tenant_customers(user_id);

CREATE TRIGGER trg_tenant_customers_updated_at
BEFORE UPDATE ON tenant_customers
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE tenant_customers ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_customers
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- ==============================================================================
-- 7. MODULE: CATALOG
-- ==============================================================================

-- Table: categories
CREATE TABLE categories (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   UUID         NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    name        VARCHAR(100) NOT NULL,
    description TEXT,
    sort_order  INTEGER      NOT NULL DEFAULT 0,
    is_active   BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_categories_tenant_id ON categories(tenant_id);

CREATE TRIGGER trg_categories_updated_at
BEFORE UPDATE ON categories
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE categories ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON categories
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Table: taxes
-- is_inclusive: TRUE indica que los precios de venta de los productos ya incluyen este impuesto.
-- UNIQUE(id, tenant_id): habilita FK compuestas desde products y order_items
-- para prevenir asignaciones cross-tenant a nivel de base de datos.
-- ON DELETE RESTRICT: impide eliminar un tenant que tenga impuestos configurados.
CREATE TABLE taxes (
    id           UUID          PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID          NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    name         VARCHAR(50)   NOT NULL,
    rate         NUMERIC(5, 2) NOT NULL,
    code         VARCHAR(20),
    is_inclusive BOOLEAN       NOT NULL DEFAULT TRUE,
    is_active    BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_taxes_id_tenant UNIQUE (id, tenant_id)
);

CREATE INDEX idx_taxes_tenant_id ON taxes(tenant_id);

CREATE TRIGGER trg_taxes_updated_at
BEFORE UPDATE ON taxes
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE taxes ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON taxes
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Table: products
-- UNIQUE(id, tenant_id): habilita llaves foráneas compuestas desde cart_items y order_items
-- para prevenir inyecciones cross-tenant a nivel de base de datos.
-- FK compuesta (tax_id, tenant_id): garantiza que el impuesto pertenezca al mismo tenant.
-- ON DELETE RESTRICT en tax_id: impide eliminar un impuesto asignado a productos.
CREATE TABLE products (
    id           UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID         NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    category_id  UUID         REFERENCES categories(id) ON DELETE SET NULL,
    tax_id       UUID,
    name         VARCHAR(150) NOT NULL,
    description  TEXT,
    image_url    TEXT,
    cost         NUMERIC(10, 2) NOT NULL DEFAULT 0.00
        CONSTRAINT chk_products_cost_non_negative CHECK (cost >= 0),
    stock        INTEGER      NOT NULL DEFAULT 0
        CONSTRAINT chk_products_stock_non_negative CHECK (stock >= 0),
    is_available BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_products_id_tenant UNIQUE (id, tenant_id),
    CONSTRAINT products_tax_tenant_fkey
        FOREIGN KEY (tax_id, tenant_id) REFERENCES taxes(id, tenant_id) ON DELETE RESTRICT
);

CREATE INDEX idx_products_tenant_id       ON products(tenant_id);
CREATE INDEX idx_products_category_id     ON products(category_id);
CREATE INDEX idx_products_tax_id          ON products(tax_id);
CREATE INDEX idx_products_tenant_available ON products(tenant_id, is_available);
CREATE INDEX idx_products_tenant_stock    ON products(tenant_id, stock);

CREATE TRIGGER trg_products_updated_at
BEFORE UPDATE ON products
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE products ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON products
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Table: product_prices
-- days_of_week: 1NF estricta mediante SMALLINT[] con valores ISO (1=Lunes ... 7=Domingo).
-- Permite búsquedas indexadas de alta velocidad mediante operador <@ e índice GIN.
CREATE TABLE product_prices (
    id                  UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    product_id          UUID           NOT NULL REFERENCES products(id) ON DELETE CASCADE,
    name                VARCHAR(100)   NOT NULL,
    price               NUMERIC(10, 2) NOT NULL,
    is_base             BOOLEAN        NOT NULL DEFAULT FALSE,
    discount_percentage NUMERIC(5, 2),
    start_date          DATE,
    end_date            DATE,
    start_time          TIME,
    end_time            TIME,
    days_of_week        SMALLINT[],
    priority            INTEGER        NOT NULL DEFAULT 0,
    is_active           BOOLEAN        NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_product_prices_days_valid
        CHECK (days_of_week <@ ARRAY[1,2,3,4,5,6,7]::SMALLINT[])
);

CREATE INDEX idx_product_prices_product_id     ON product_prices(product_id);
CREATE INDEX idx_product_prices_product_active ON product_prices(product_id, is_active);
CREATE INDEX idx_product_prices_product_base   ON product_prices(product_id, is_base);
CREATE INDEX idx_product_prices_priority       ON product_prices(priority DESC);
CREATE INDEX idx_product_prices_days           ON product_prices USING GIN(days_of_week);

CREATE TRIGGER trg_product_prices_updated_at
BEFORE UPDATE ON product_prices
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- ==============================================================================
-- 7B. MODULE: INVENTORY
-- ==============================================================================

-- Table: product_stock
CREATE TABLE product_stock (
    id            UUID        PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id     UUID        NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    product_id    UUID        NOT NULL UNIQUE,
    current_stock INTEGER     NOT NULL DEFAULT 0
        CONSTRAINT chk_product_stock_non_negative CHECK (current_stock >= 0),
    created_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_product_stock_id_tenant UNIQUE (id, tenant_id),
    CONSTRAINT product_stock_product_tenant_fkey
        FOREIGN KEY (product_id, tenant_id) REFERENCES products(id, tenant_id) ON DELETE CASCADE
);

CREATE INDEX idx_product_stock_tenant_id ON product_stock(tenant_id);

CREATE TRIGGER trg_product_stock_updated_at
BEFORE UPDATE ON product_stock
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE product_stock ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON product_stock
    USING (tenant_id::TEXT = (SELECT current_setting('app.current_tenant_id', true)));

-- Table: product_stock_entries
CREATE TABLE product_stock_entries (
    id               UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id        UUID           NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    product_id       UUID           NOT NULL,
    product_stock_id UUID           NOT NULL,
    quantity         INTEGER        NOT NULL
        CONSTRAINT chk_product_stock_entries_quantity_positive CHECK (quantity > 0),
    unit_cost        NUMERIC(10, 2) NOT NULL
        CONSTRAINT chk_product_stock_entries_unit_cost_non_negative CHECK (unit_cost >= 0),
    total_cost       NUMERIC(12, 2) NOT NULL
        CONSTRAINT chk_product_stock_entries_total_cost_non_negative CHECK (total_cost >= 0),
    notes            VARCHAR(255),
    created_by       UUID           REFERENCES users(id) ON DELETE SET NULL,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT product_stock_entries_product_tenant_fkey
        FOREIGN KEY (product_id, tenant_id) REFERENCES products(id, tenant_id) ON DELETE CASCADE,
    CONSTRAINT product_stock_entries_stock_tenant_fkey
        FOREIGN KEY (product_stock_id, tenant_id) REFERENCES product_stock(id, tenant_id) ON DELETE CASCADE
);

CREATE INDEX idx_product_stock_entries_tenant_created   ON product_stock_entries(tenant_id, created_at DESC);
CREATE INDEX idx_product_stock_entries_tenant_product   ON product_stock_entries(tenant_id, product_id, created_at DESC);
CREATE INDEX idx_product_stock_entries_product_stock_id ON product_stock_entries(product_stock_id);
CREATE INDEX idx_product_stock_entries_created_by       ON product_stock_entries(created_by);

ALTER TABLE product_stock_entries ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON product_stock_entries
    USING (tenant_id::TEXT = (SELECT current_setting('app.current_tenant_id', true)));

-- ==============================================================================
-- 8. MODULE: CART
-- ==============================================================================

-- Table: carts
-- total: columna sincronizada en tiempo real mediante el trigger trg_cart_items_sync_total.
CREATE TABLE carts (
    id          UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id   UUID           NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    customer_id UUID           NOT NULL,
    total       NUMERIC(10, 2) NOT NULL DEFAULT 0.00,
    notes       TEXT,
    created_at  TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_carts_tenant_customer UNIQUE (tenant_id, customer_id),
    CONSTRAINT carts_tenant_customer_fkey
        FOREIGN KEY (tenant_id, customer_id) REFERENCES tenant_customers(tenant_id, user_id) ON DELETE CASCADE
);

CREATE INDEX idx_carts_tenant_id   ON carts(tenant_id);
CREATE INDEX idx_carts_customer_id ON carts(customer_id);

CREATE TRIGGER trg_carts_updated_at
BEFORE UPDATE ON carts
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE carts ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON carts
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Table: cart_items
-- tenant_id + FK compuesta: previene cross-tenant leakage.
-- subtotal: 3NF estricta mediante GENERATED ALWAYS AS (quantity * unit_price) STORED.
CREATE TABLE cart_items (
    id         UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    cart_id    UUID           NOT NULL REFERENCES carts(id) ON DELETE CASCADE,
    tenant_id  UUID           NOT NULL,
    product_id UUID           NOT NULL,
    quantity   INTEGER        NOT NULL DEFAULT 1,
    unit_price NUMERIC(10, 2) NOT NULL,
    subtotal   NUMERIC(10, 2) GENERATED ALWAYS AS (quantity * unit_price) STORED,
    notes      TEXT,
    created_at TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT cart_items_product_tenant_fkey
        FOREIGN KEY (product_id, tenant_id) REFERENCES products(id, tenant_id)
);

CREATE INDEX idx_cart_items_cart_id    ON cart_items(cart_id);
CREATE INDEX idx_cart_items_product_id ON cart_items(product_id);
CREATE INDEX idx_cart_items_tenant_id  ON cart_items(tenant_id);

CREATE TRIGGER trg_cart_items_updated_at
BEFORE UPDATE ON cart_items
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE cart_items ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON cart_items
    USING (cart_id IN (SELECT id FROM carts));

-- Trigger de sincronización de total en carts
CREATE OR REPLACE FUNCTION update_cart_total()
RETURNS TRIGGER AS $$
BEGIN
    UPDATE carts SET total = (
        SELECT COALESCE(SUM(quantity * unit_price), 0.00)
        FROM cart_items
        WHERE cart_id = COALESCE(NEW.cart_id, OLD.cart_id)
    ) WHERE id = COALESCE(NEW.cart_id, OLD.cart_id);
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_cart_items_sync_total
AFTER INSERT OR UPDATE OR DELETE ON cart_items
FOR EACH ROW EXECUTE FUNCTION update_cart_total();

-- ==============================================================================
-- 9. MODULE: ORDER
-- ==============================================================================

-- Table: orders
-- total: GENERATED ALWAYS AS (subtotal + tax_total + delivery_fee) STORED.
-- tax_total: suma de impuestos de todos los items (snapshot histórico).
-- CONSTRAINT uk_orders_tenant_number: unicidad de número de pedido por tenant.
-- address_id: FK opcional hacia customer_addresses para trazabilidad de recurrencia.
CREATE TABLE orders (
    id                UUID                  PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID                  NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    customer_id       UUID                  NOT NULL,
    delivery_staff_id UUID                  REFERENCES users(id) ON DELETE SET NULL,
    address_id        UUID                  REFERENCES customer_addresses(id) ON DELETE SET NULL,
    order_number      VARCHAR(20)           NOT NULL,
    billing_type      VARCHAR(20)
        CONSTRAINT chk_orders_billing_type CHECK (billing_type IN ('BOLETA', 'FACTURA')),
    dni                   VARCHAR(20),
    customer_billing_name VARCHAR(255),
    ruc                   VARCHAR(20),
    business_name         VARCHAR(255),
    fiscal_address        VARCHAR(255),
    receipt_series        VARCHAR(4),
    receipt_correlative   INTEGER,
    receipt_number        VARCHAR(20),
    receipt_issued_at     TIMESTAMPTZ,
    issuer_ruc            VARCHAR(20),
    issuer_business_name  VARCHAR(255),
    issuer_fiscal_address VARCHAR(255),
    delivery_type         VARCHAR(50)           NOT NULL DEFAULT 'DELIVERY'
        CONSTRAINT chk_orders_delivery_type CHECK (delivery_type IN ('DELIVERY', 'TAKEAWAY', 'DINE_IN')),
    table_number          VARCHAR(30),
    status            VARCHAR(50)           NOT NULL DEFAULT 'PENDIENTE'
        CONSTRAINT chk_orders_status CHECK (status IN ('PENDIENTE', 'EN_PREPARACION', 'LISTO_PARA_ENTREGA', 'EN_CAMINO', 'ENTREGADO', 'CANCELADO')),
    delivery_address  TEXT,
    delivery_location geometry(Point, 4326),
    subtotal          NUMERIC(10, 2)        NOT NULL,
    tax_total         NUMERIC(10, 2)        NOT NULL DEFAULT 0.00,
    delivery_fee      NUMERIC(10, 2)        NOT NULL DEFAULT 0.00,
    total             NUMERIC(10, 2)        GENERATED ALWAYS AS (subtotal + tax_total + delivery_fee) STORED,
    notes             TEXT,
    created_at        TIMESTAMPTZ           NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ           NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_orders_tenant_number UNIQUE (tenant_id, order_number),
    CONSTRAINT orders_tenant_customer_fkey
        FOREIGN KEY (tenant_id, customer_id) REFERENCES tenant_customers(tenant_id, user_id) ON DELETE RESTRICT
);

CREATE INDEX idx_orders_tenant_id          ON orders(tenant_id);
CREATE INDEX idx_orders_customer_id        ON orders(customer_id);
CREATE INDEX idx_orders_delivery_staff_id  ON orders(delivery_staff_id);
CREATE INDEX idx_orders_address_id         ON orders(address_id);
CREATE INDEX idx_orders_tenant_status      ON orders(tenant_id, status);
CREATE INDEX idx_orders_tenant_status_created_at ON orders(tenant_id, status, created_at);
CREATE UNIQUE INDEX uk_orders_tenant_receipt_number ON orders(tenant_id, receipt_number) WHERE receipt_number IS NOT NULL;
CREATE INDEX idx_orders_delivery_location  ON orders USING GIST(delivery_location);

CREATE TRIGGER trg_orders_updated_at
BEFORE UPDATE ON orders
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON orders
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- Trigger de sincronización de estadísticas acumuladas en tenant_customers
CREATE OR REPLACE FUNCTION sync_tenant_customer_stats()
RETURNS TRIGGER AS $$
DECLARE
    v_tenant_id   UUID;
    v_customer_id UUID;
BEGIN
    v_tenant_id   := COALESCE(NEW.tenant_id, OLD.tenant_id);
    v_customer_id := COALESCE(NEW.customer_id, OLD.customer_id);

    UPDATE tenant_customers SET
        total_orders   = (SELECT COUNT(*) FROM orders WHERE tenant_id = v_tenant_id AND customer_id = v_customer_id AND status != 'CANCELADO'),
        first_order_at = (SELECT MIN(created_at) FROM orders WHERE tenant_id = v_tenant_id AND customer_id = v_customer_id AND status != 'CANCELADO'),
        last_order_at  = (SELECT MAX(created_at) FROM orders WHERE tenant_id = v_tenant_id AND customer_id = v_customer_id AND status != 'CANCELADO')
    WHERE tenant_id = v_tenant_id AND user_id = v_customer_id;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_orders_sync_customer_stats
AFTER INSERT OR UPDATE OF status OR DELETE ON orders
FOR EACH ROW EXECUTE FUNCTION sync_tenant_customer_stats();

-- Table: order_items
-- tenant_id + FK compuesta: aislamiento estricto por tenant.
-- product_name: fotografía histórica inmutable del ítem al emitir la comanda.
-- subtotal: GENERATED ALWAYS AS (quantity * unit_price) STORED — base sin impuesto.
-- tax_id, tax_rate, tax_amount: snapshot histórico del impuesto aplicado al emitir la venta.
-- tax_rate y tax_amount son inmutables: no se recalculan si la tasa legal cambia en el futuro.
CREATE TABLE order_items (
    id           UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id     UUID           NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    tenant_id    UUID           NOT NULL,
    product_id   UUID,
    price_id     UUID           REFERENCES product_prices(id) ON DELETE SET NULL,
    tax_id       UUID,
    product_name VARCHAR(150)   NOT NULL,
    unit_price   NUMERIC(10, 2) NOT NULL,
    unit_cost    NUMERIC(10, 2) NOT NULL DEFAULT 0.00
        CONSTRAINT chk_order_items_unit_cost_non_negative CHECK (unit_cost >= 0),
    quantity     INTEGER        NOT NULL,
    subtotal     NUMERIC(10, 2) GENERATED ALWAYS AS (quantity * unit_price) STORED,
    tax_rate     NUMERIC(5, 2)  NOT NULL DEFAULT 0.00,
    tax_amount   NUMERIC(10, 2) NOT NULL DEFAULT 0.00,
    notes        TEXT,
    created_at   TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT order_items_product_tenant_fkey
        FOREIGN KEY (product_id, tenant_id) REFERENCES products(id, tenant_id),
    CONSTRAINT order_items_tax_tenant_fkey
        FOREIGN KEY (tax_id, tenant_id) REFERENCES taxes(id, tenant_id) ON DELETE RESTRICT
);

CREATE INDEX idx_order_items_order_id   ON order_items(order_id);
CREATE INDEX idx_order_items_product_id ON order_items(product_id);
CREATE INDEX idx_order_items_price_id   ON order_items(price_id);
CREATE INDEX idx_order_items_tax_id     ON order_items(tax_id);
CREATE INDEX idx_order_items_tenant_id  ON order_items(tenant_id);

CREATE TRIGGER trg_order_items_updated_at
BEFORE UPDATE ON order_items
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE order_items ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON order_items
    USING (order_id IN (SELECT id FROM orders));

-- ==============================================================================
-- 10. MODULE: PAYMENT
-- ==============================================================================

-- Table: payments
-- checkout_snapshot: JSONB con el pedido calculado (items, precios e impuestos congelados).
-- raw_response: JSONB sanitizado por la aplicación, excluyendo datos de tarjeta y PII.
CREATE TABLE payments (
    id                UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id         UUID           NOT NULL REFERENCES tenants(id) ON DELETE RESTRICT,
    customer_id       UUID           NOT NULL,
    order_id          UUID           UNIQUE REFERENCES orders(id) ON DELETE SET NULL,
    mp_order_id       VARCHAR(100)   UNIQUE,
    mp_payment_id     VARCHAR(100),
    checkout_url      TEXT,
    payment_method    VARCHAR(50),
    status            VARCHAR(50)    NOT NULL DEFAULT 'PENDING'
        CONSTRAINT chk_payments_status CHECK (status IN (
            'PENDING', 'IN_PROCESS', 'APPROVED', 'REJECTED', 'CANCELED',
            'EXPIRED', 'REFUND_PENDING', 'REFUNDED', 'CHARGED_BACK'
        )),
    status_detail     VARCHAR(100),
    amount            NUMERIC(10, 2) NOT NULL,
    currency          VARCHAR(3)     NOT NULL DEFAULT 'PEN',
    checkout_snapshot JSONB          NOT NULL,
    raw_response      JSONB,
    expires_at        TIMESTAMPTZ,
    approved_at       TIMESTAMPTZ,
    refunded_at       TIMESTAMPTZ,
    refund_reason     TEXT,
    stock_reserved    BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at        TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT payments_tenant_customer_fkey
        FOREIGN KEY (tenant_id, customer_id) REFERENCES tenant_customers(tenant_id, user_id) ON DELETE RESTRICT
);

CREATE INDEX idx_payments_order_id           ON payments(order_id);
CREATE INDEX idx_payments_tenant_id          ON payments(tenant_id);
CREATE INDEX idx_payments_mp_order_id        ON payments(mp_order_id);
CREATE INDEX idx_payments_mp_payment_id      ON payments(mp_payment_id);
CREATE INDEX idx_payments_tenant_status      ON payments(tenant_id, status);
CREATE INDEX idx_payments_customer           ON payments(tenant_id, customer_id);
CREATE INDEX idx_payments_status_created     ON payments(status, created_at);
CREATE INDEX idx_payments_pending_expires_at ON payments(expires_at) WHERE status = 'PENDING';

CREATE TRIGGER trg_payments_updated_at
BEFORE UPDATE ON payments
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE payments ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON payments
    USING (
        tenant_id::TEXT = current_setting('app.current_tenant_id', true)
        OR COALESCE(current_setting('app.current_tenant_id', true), '') = ''
    );

-- ==============================================================================
-- 11. MODULE: NOTIFICATION
-- ==============================================================================

-- Table: notifications
-- Sin RLS: un usuario recibe notificaciones de múltiples tiendas (invitaciones, pedidos, alertas).
CREATE TABLE notifications (
    id                UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    recipient_user_id UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    tenant_id         UUID         REFERENCES tenants(id) ON DELETE CASCADE,
    type              VARCHAR(50)  NOT NULL,
    title             VARCHAR(200) NOT NULL,
    message           TEXT         NOT NULL,
    action_required   BOOLEAN      NOT NULL DEFAULT FALSE,
    action_status     VARCHAR(30)  NOT NULL DEFAULT 'NONE'
        CONSTRAINT chk_notifications_action_status CHECK (action_status IN ('NONE', 'PENDING', 'ACCEPTED', 'REJECTED')),
    reference_id      UUID,
    dedup_key         VARCHAR(150),
    metadata          JSONB,
    is_read           BOOLEAN      NOT NULL DEFAULT FALSE,
    read_at           TIMESTAMPTZ,
    responded_at      TIMESTAMPTZ,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_notifications_recipient_user_id   ON notifications(recipient_user_id);
CREATE INDEX idx_notifications_tenant_id           ON notifications(tenant_id);
CREATE INDEX idx_notifications_recipient_is_read   ON notifications(recipient_user_id, is_read);
CREATE INDEX idx_notifications_recipient_dedup_key ON notifications(recipient_user_id, dedup_key);
CREATE INDEX idx_notifications_reference_id        ON notifications(reference_id);

CREATE TRIGGER trg_notifications_updated_at
BEFORE UPDATE ON notifications
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

-- ==============================================================================
-- 12. MODULE: ANALYTICS (EXPENSES & FINANCIAL DASHBOARD)
-- ==============================================================================

-- Table: tenant_expenses
-- Gastos operativos, no operativos e impuestos del restaurante para cálculo de ganancia operativa y neta.
CREATE TABLE tenant_expenses (
    id           UUID           PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id    UUID           NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    created_by   UUID           REFERENCES users(id) ON DELETE SET NULL,
    type         VARCHAR(30)    NOT NULL DEFAULT 'OPERATING'
        CONSTRAINT chk_tenant_expenses_type CHECK (type IN ('OPERATING', 'NON_OPERATING', 'INCOME_TAX')),
    category     VARCHAR(40)    NOT NULL DEFAULT 'OTHER'
        CONSTRAINT chk_tenant_expenses_category CHECK (category IN (
            'RENT', 'PAYROLL', 'UTILITIES', 'MARKETING', 'PACKAGING',
            'PLATFORM_FEES', 'MAINTENANCE', 'INCOME_TAX', 'FINANCIAL', 'OTHER'
        )),
    description  VARCHAR(255)   NOT NULL,
    amount       NUMERIC(10, 2) NOT NULL
        CONSTRAINT chk_tenant_expenses_amount_positive CHECK (amount > 0),
    expense_date DATE           NOT NULL,
    notes        TEXT,
    created_at   TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   TIMESTAMPTZ    NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_tenant_expenses_tenant_date      ON tenant_expenses(tenant_id, expense_date DESC);
CREATE INDEX idx_tenant_expenses_tenant_type_date ON tenant_expenses(tenant_id, type, expense_date);

CREATE TRIGGER trg_tenant_expenses_updated_at
BEFORE UPDATE ON tenant_expenses
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE tenant_expenses ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_expenses
    USING (tenant_id::TEXT = (SELECT current_setting('app.current_tenant_id', true)));

-- ==============================================================================
-- 12.1 BILLING: CACHÉ DE CONSULTAS RUC/DNI Y CORRELATIVOS POR RESTAURANTE
-- ==============================================================================

CREATE TABLE document_lookup_cache (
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

CREATE TABLE tenant_receipt_counters (
    tenant_id        UUID        NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    billing_type     VARCHAR(20) NOT NULL
        CONSTRAINT chk_receipt_counter_billing_type CHECK (billing_type IN ('BOLETA', 'FACTURA')),
    series           VARCHAR(4)  NOT NULL,
    last_correlative INTEGER     NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, billing_type)
);

CREATE TRIGGER trg_tenant_receipt_counters_updated_at
BEFORE UPDATE ON tenant_receipt_counters
FOR EACH ROW EXECUTE FUNCTION update_updated_at_column();

ALTER TABLE tenant_receipt_counters ENABLE ROW LEVEL SECURITY;
CREATE POLICY tenant_isolation ON tenant_receipt_counters
    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true));

-- ==============================================================================
-- 13. SECURITY HARDENING & FORCE ROW LEVEL SECURITY (FASE 9)
-- ==============================================================================

-- Forzar Row Level Security incluso para el propietario de las tablas
ALTER TABLE tenant_members      FORCE ROW LEVEL SECURITY;
ALTER TABLE tenant_customers    FORCE ROW LEVEL SECURITY;
ALTER TABLE categories          FORCE ROW LEVEL SECURITY;
ALTER TABLE taxes               FORCE ROW LEVEL SECURITY;
ALTER TABLE products              FORCE ROW LEVEL SECURITY;
ALTER TABLE product_stock         FORCE ROW LEVEL SECURITY;
ALTER TABLE product_stock_entries FORCE ROW LEVEL SECURITY;
ALTER TABLE carts                 FORCE ROW LEVEL SECURITY;
ALTER TABLE cart_items          FORCE ROW LEVEL SECURITY;
ALTER TABLE orders              FORCE ROW LEVEL SECURITY;
ALTER TABLE order_items         FORCE ROW LEVEL SECURITY;
ALTER TABLE payments            FORCE ROW LEVEL SECURITY;
ALTER TABLE tenant_expenses     FORCE ROW LEVEL SECURITY;
ALTER TABLE tenant_receipt_counters FORCE ROW LEVEL SECURITY;

-- Rol de aplicación sin privilegios de superusuario ni evasión de RLS (NOBYPASSRLS)
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'nexofood_app') THEN
        CREATE ROLE nexofood_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
    ELSE
        ALTER ROLE nexofood_app NOSUPERUSER NOCREATEDB NOCREATEROLE NOBYPASSRLS;
    END IF;
END
$$;

GRANT USAGE ON SCHEMA public TO nexofood_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO nexofood_app;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO nexofood_app;