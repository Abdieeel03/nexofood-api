package lat.nexofood.api.modules.inventory.infrastructure.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Inicializador automático que aplica en el arranque los índices y las políticas de
 * Row-Level Security (RLS) multi-tenant sobre {@code product_stock} y {@code product_stock_entries}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class InventoryRlsInitializer {

    private final JdbcTemplate jdbcTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void initializeInventoryIndexesAndRls() {
        try {
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_product_stock_tenant_id " +
                    "ON product_stock (tenant_id)"
            );
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_product_stock_entries_tenant_created " +
                    "ON product_stock_entries (tenant_id, created_at DESC)"
            );
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_product_stock_entries_tenant_product " +
                    "ON product_stock_entries (tenant_id, product_id, created_at DESC)"
            );
            jdbcTemplate.execute(
                    "CREATE INDEX IF NOT EXISTS idx_product_stock_entries_product_stock_id " +
                    "ON product_stock_entries (product_stock_id)"
            );

            jdbcTemplate.execute("ALTER TABLE product_stock ENABLE ROW LEVEL SECURITY");
            jdbcTemplate.execute("ALTER TABLE product_stock FORCE ROW LEVEL SECURITY");
            jdbcTemplate.execute(
                    "DO $$ BEGIN " +
                    "IF NOT EXISTS (" +
                    "  SELECT 1 FROM pg_policies WHERE tablename = 'product_stock' AND policyname = 'tenant_isolation'" +
                    ") THEN " +
                    "  CREATE POLICY tenant_isolation ON product_stock " +
                    "    USING (tenant_id::TEXT = (SELECT current_setting('app.current_tenant_id', true))); " +
                    "END IF; " +
                    "END $$;"
            );

            jdbcTemplate.execute("ALTER TABLE product_stock_entries ENABLE ROW LEVEL SECURITY");
            jdbcTemplate.execute("ALTER TABLE product_stock_entries FORCE ROW LEVEL SECURITY");
            jdbcTemplate.execute(
                    "DO $$ BEGIN " +
                    "IF NOT EXISTS (" +
                    "  SELECT 1 FROM pg_policies WHERE tablename = 'product_stock_entries' AND policyname = 'tenant_isolation'" +
                    ") THEN " +
                    "  CREATE POLICY tenant_isolation ON product_stock_entries " +
                    "    USING (tenant_id::TEXT = (SELECT current_setting('app.current_tenant_id', true))); " +
                    "END IF; " +
                    "END $$;"
            );

            jdbcTemplate.execute(
                    "DO $$ BEGIN " +
                    "IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'nexofood_app') THEN " +
                    "  GRANT SELECT, INSERT, UPDATE, DELETE ON product_stock, product_stock_entries TO nexofood_app; " +
                    "END IF; " +
                    "END $$;"
            );

            log.info("Índices e aislamiento RLS activados en product_stock y product_stock_entries.");
        } catch (Exception ex) {
            log.debug("Omitiendo inicialización DDL/RLS para inventory (entorno de test o sin privilegios DDL): {}",
                    ex.getMessage());
        }
    }
}
