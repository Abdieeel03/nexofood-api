package lat.nexofood.api.modules.billing.infrastructure.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class BillingRlsInitializer {

    private final JdbcTemplate jdbcTemplate;

    @EventListener(ApplicationReadyEvent.class)
    public void initializeBillingRls() {
        try {
            String tableName = "tenant_receipt_counters";
            jdbcTemplate.execute("ALTER TABLE " + tableName + " ENABLE ROW LEVEL SECURITY");
            jdbcTemplate.execute("ALTER TABLE " + tableName + " FORCE ROW LEVEL SECURITY");
            jdbcTemplate.execute(
                    "DO $$ BEGIN " +
                    "IF NOT EXISTS (" +
                    "  SELECT 1 FROM pg_policies WHERE tablename = '" + tableName + "' AND policyname = 'tenant_isolation'" +
                    ") THEN " +
                    "  CREATE POLICY tenant_isolation ON " + tableName +
                    "    USING (tenant_id::TEXT = current_setting('app.current_tenant_id', true)); " +
                    "END IF; " +
                    "END $$;"
            );
            log.info("Políticas RLS activadas en {}.", tableName);
        } catch (Exception ex) {
            log.debug("Omitiendo inicialización RLS para billing (entorno de test o sin privilegios DDL): {}", ex.getMessage());
        }
    }
}
