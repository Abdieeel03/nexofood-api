package lat.nexofood.api.modules.billing.infrastructure.repository;

import jakarta.persistence.LockModeType;
import lat.nexofood.api.modules.billing.domain.TenantReceiptCounter;
import lat.nexofood.api.modules.billing.domain.TenantReceiptCounterId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface TenantReceiptCounterRepository extends JpaRepository<TenantReceiptCounter, TenantReceiptCounterId> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT c FROM TenantReceiptCounter c WHERE c.id = :id")
    Optional<TenantReceiptCounter> findByIdForUpdate(@Param("id") TenantReceiptCounterId id);
}
