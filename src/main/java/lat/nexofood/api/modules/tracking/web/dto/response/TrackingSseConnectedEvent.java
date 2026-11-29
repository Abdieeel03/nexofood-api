package lat.nexofood.api.modules.tracking.web.dto.response;

import lombok.Builder;

import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record TrackingSseConnectedEvent(
        String status,
        String scope,
        UUID tenantId,
        UUID orderId,
        OffsetDateTime connectedAt
) {
}
