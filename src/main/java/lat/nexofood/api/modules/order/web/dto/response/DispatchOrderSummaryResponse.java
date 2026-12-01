package lat.nexofood.api.modules.order.web.dto.response;

import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lombok.Builder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record DispatchOrderSummaryResponse(
        UUID id,
        String orderNumber,
        OrderStatus status,
        DeliveryStatus deliveryStatus,
        String customerFullName,
        String customerPhone,
        String deliveryAddress,
        UUID deliveryStaffId,
        String deliveryStaffName,
        UUID pendingOfferDriverId,
        String pendingOfferDriverName,
        Integer rejectedOfferCount,
        BigDecimal estimatedDistanceKm,
        Integer estimatedDeliveryMinutes,
        OffsetDateTime createdAt,
        OffsetDateTime arrivedAtStoreAt,
        OffsetDateTime dispatchedAt
) {}
