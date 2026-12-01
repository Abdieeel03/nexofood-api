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
        } catch (Exception ex) {
            log.debug("Omitiendo backfill/índices de delivery (entorno de test o sin privilegios DDL): {}",
                    ex.getMessage());
        }
    }
}
