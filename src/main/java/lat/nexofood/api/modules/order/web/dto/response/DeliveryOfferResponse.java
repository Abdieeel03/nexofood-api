package lat.nexofood.api.modules.order.web.dto.response;

import lat.nexofood.api.modules.order.domain.DeliveryOfferStatus;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record DeliveryOfferResponse(
        UUID id,
        UUID orderId,
        String orderNumber,
        UUID driverId,
        String driverName,
        DeliveryOfferStatus status,
        BigDecimal distanceToStoreKm,
        String pickupStoreName,
        String pickupAddress,
        String deliveryAddress,
        BigDecimal estimatedDistanceKm,
        Integer estimatedDeliveryMinutes,
        OffsetDateTime createdAt,
        OffsetDateTime respondedAt
) {}
