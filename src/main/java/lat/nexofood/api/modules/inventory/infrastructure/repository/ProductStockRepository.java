package lat.nexofood.api.modules.inventory.infrastructure.repository;

import jakarta.persistence.LockModeType;
import lat.nexofood.api.modules.inventory.domain.ProductStock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductStockRepository extends JpaRepository<ProductStock, UUID> {

    Optional<ProductStock> findByProductIdAndTenantId(UUID productId, UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ps FROM ProductStock ps WHERE ps.product.id = :productId AND ps.tenant.id = :tenantId")
    Optional<ProductStock> findByProductIdAndTenantIdForUpdate(
            @Param("productId") UUID productId,
            @Param("tenantId") UUID tenantId
    );

    List<ProductStock> findAllByTenantId(UUID tenantId);

    List<ProductStock> findAllByTenantIdAndProductIdIn(UUID tenantId, Collection<UUID> productIds);
}
