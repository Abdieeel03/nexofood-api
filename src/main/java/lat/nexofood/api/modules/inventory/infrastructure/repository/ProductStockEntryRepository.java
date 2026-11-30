package lat.nexofood.api.modules.inventory.infrastructure.repository;

import lat.nexofood.api.modules.inventory.domain.ProductStockEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Repository
public interface ProductStockEntryRepository
        extends JpaRepository<ProductStockEntry, UUID>, JpaSpecificationExecutor<ProductStockEntry> {

    @Query("""
            SELECT
                pse.product.id AS productId,
                COUNT(pse.id) AS entriesCount,
                COALESCE(SUM(pse.totalCost), 0) AS accumulatedCost
            FROM ProductStockEntry pse
            WHERE pse.tenant.id = :tenantId
              AND pse.product.id IN :productIds
            GROUP BY pse.product.id
            """)
    List<ProductEntrySummaryProjection> summarizeByTenantAndProductIds(
            @Param("tenantId") UUID tenantId,
            @Param("productIds") Collection<UUID> productIds
    );

    interface ProductEntrySummaryProjection {
        UUID getProductId();
        Long getEntriesCount();
        BigDecimal getAccumulatedCost();
    }
}
