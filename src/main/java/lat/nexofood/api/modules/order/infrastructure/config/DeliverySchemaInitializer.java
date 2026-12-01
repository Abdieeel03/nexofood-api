package lat.nexofood.api.modules.order.infrastructure.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Inicializa valores por defecto para registros existentes e índices operativos
 * de reparto tras la sincronización de esquema JPA.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeliverySchemaInitializer {

    private final JdbcTemplate jdbcTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void initializeDeliverySchemaAndBackfill() {
        try {
            jdbcTemplate.execute(
                    "UPDATE orders SET delivery_status = 'NO_REPARTO' " +
                    "WHERE delivery_status IS NULL AND delivery_type IN ('TAKEAWAY', 'DINE_IN')"
            );
            jdbcTemplate.execute(
                    "UPDATE orders SET delivery_status = CASE status " +
                    "  WHEN 'ENTREGADO' THEN 'ENTREGADO' " +
                    "  WHEN 'EN_CAMINO' THEN 'EN_CAMINO' " +
                    "  WHEN 'LISTO_PARA_ENTREGA' THEN 'ESPERANDO_REPARTIDOR' " +
                    "  ELSE 'PENDIENTE_ASIGNACION' " +
                    "END " +
                    "WHERE delivery_status IS NULL AND delivery_type = 'DELIVERY'"
            );
            jdbcTemplate.execute(
                    "UPDATE tenant_members SET is_available = TRUE WHERE is_available IS NULL"
            );
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_orders_tenant_driver_status " +
                    "ON orders (tenant_id, delivery_staff_id, status)"
            );
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_delivery_offers_tenant_driver_status " +
                    "ON delivery_offers (tenant_id, driver_id, status)"
            );

            initializeOrderAndCartComputedColumns();
        } catch (Exception ex) {
            log.debug("Omitiendo backfill/índices de delivery (entorno de test o sin privilegios DDL): {}",
                    ex.getMessage());
        }
    }

    private void initializeOrderAndCartComputedColumns() {
        // Si la base de datos creó orders.total u order_items.subtotal / cart_items.subtotal
        // como columnas normales (no GENERATED ALWAYS), se rellenan los nulos y se crean triggers.
        jdbcTemplate.execute(
                "DO $$ BEGIN " +
                "IF EXISTS (" +
                "  SELECT 1 FROM information_schema.columns " +
                "  WHERE table_schema = 'public' AND table_name = 'orders' AND column_name = 'total' AND is_generated = 'NEVER'" +
                ") THEN " +
                "  UPDATE orders SET total = ROUND((COALESCE(subtotal, 0) + COALESCE(tax_total, 0) + COALESCE(delivery_fee, 0))::numeric, 2) WHERE total IS NULL; " +
                "  CREATE OR REPLACE FUNCTION compute_order_total() RETURNS TRIGGER AS $fn$ " +
                "  BEGIN " +
                "    NEW.total := ROUND((COALESCE(NEW.subtotal, 0) + COALESCE(NEW.tax_total, 0) + COALESCE(NEW.delivery_fee, 0))::numeric, 2); " +
                "    RETURN NEW; " +
                "  END; $fn$ LANGUAGE plpgsql; " +
                "  DROP TRIGGER IF EXISTS trg_orders_compute_total ON orders; " +
                "  CREATE TRIGGER trg_orders_compute_total BEFORE INSERT OR UPDATE ON orders FOR EACH ROW EXECUTE FUNCTION compute_order_total(); " +
                "END IF; " +
                "END $$;"
        );

        jdbcTemplate.execute(
                "DO $$ BEGIN " +
                "IF EXISTS (" +
                "  SELECT 1 FROM information_schema.columns " +
                "  WHERE table_schema = 'public' AND table_name = 'order_items' AND column_name = 'subtotal' AND is_generated = 'NEVER'" +
                ") THEN " +
                "  UPDATE order_items SET subtotal = ROUND((COALESCE(quantity, 0) * COALESCE(unit_price, 0))::numeric, 2) WHERE subtotal IS NULL; " +
                "  CREATE OR REPLACE FUNCTION compute_line_subtotal() RETURNS TRIGGER AS $fn$ " +
                "  BEGIN " +
                "    NEW.subtotal := ROUND((COALESCE(NEW.quantity, 0) * COALESCE(NEW.unit_price, 0))::numeric, 2); " +
                "    RETURN NEW; " +
                "  END; $fn$ LANGUAGE plpgsql; " +
                "  DROP TRIGGER IF EXISTS trg_order_items_compute_subtotal ON order_items; " +
                "  CREATE TRIGGER trg_order_items_compute_subtotal BEFORE INSERT OR UPDATE ON order_items FOR EACH ROW EXECUTE FUNCTION compute_line_subtotal(); " +
                "END IF; " +
                "END $$;"
        );

        jdbcTemplate.execute(
                "DO $$ BEGIN " +
                "IF EXISTS (" +
                "  SELECT 1 FROM information_schema.columns " +
                "  WHERE table_schema = 'public' AND table_name = 'cart_items' AND column_name = 'subtotal' AND is_generated = 'NEVER'" +
                ") THEN " +
                "  UPDATE cart_items SET subtotal = ROUND((COALESCE(quantity, 0) * COALESCE(unit_price, 0))::numeric, 2) WHERE subtotal IS NULL; " +
                "  CREATE OR REPLACE FUNCTION compute_line_subtotal() RETURNS TRIGGER AS $fn$ " +
                "  BEGIN " +
                "    NEW.subtotal := ROUND((COALESCE(NEW.quantity, 0) * COALESCE(NEW.unit_price, 0))::numeric, 2); " +
                "    RETURN NEW; " +
                "  END; $fn$ LANGUAGE plpgsql; " +
                "  DROP TRIGGER IF EXISTS trg_cart_items_compute_subtotal ON cart_items; " +
                "  CREATE TRIGGER trg_cart_items_compute_subtotal BEFORE INSERT OR UPDATE ON cart_items FOR EACH ROW EXECUTE FUNCTION compute_line_subtotal(); " +
                "END IF; " +
                "END $$;"
        );
    }
}
