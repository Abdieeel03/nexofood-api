package lat.nexofood.api.modules.order.infrastructure.repository;

import lat.nexofood.api.modules.order.domain.DeliveryOffer;
import lat.nexofood.api.modules.order.domain.DeliveryOfferStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface DeliveryOfferRepository extends JpaRepository<DeliveryOffer, UUID> {

    Optional<DeliveryOffer> findByIdAndTenantId(UUID id, UUID tenantId);

    List<DeliveryOffer> findAllByTenantIdAndDriverIdAndStatusOrderByCreatedAtAsc(
            UUID tenantId,
            UUID driverId,
            DeliveryOfferStatus status
    );

    List<DeliveryOffer> findAllByOrderIdAndStatus(UUID orderId, DeliveryOfferStatus status);

    List<DeliveryOffer> findAllByOrderId(UUID orderId);

    List<DeliveryOffer> findAllByTenantIdAndStatus(UUID tenantId, DeliveryOfferStatus status);

    boolean existsByOrderIdAndDriverIdAndStatusIn(
            UUID orderId,
            UUID driverId,
            Collection<DeliveryOfferStatus> statuses
    );
}
