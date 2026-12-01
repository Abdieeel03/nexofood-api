package lat.nexofood.api.modules.order.web.dto.response;

import lombok.Builder;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Builder
public record DispatchDriverSummaryResponse(
        UUID userId,
        String fullName,
        String email,
        String phone,
        Boolean isAvailable,
        Boolean hasLocation,
        Double distanceToStoreKm,
        OffsetDateTime lastLocationAt,
        Integer activeOrderCount,
        Integer pendingOfferCount,
        List<DispatchOrderSummaryResponse> assignedOrders
) {}
