package lat.nexofood.api.modules.tracking.web.dto.response;

import lombok.Builder;

import java.time.OffsetDateTime;

@Builder
public record TrackingStreamTicketResponse(
        String ticket,
        long expiresInSeconds,
        OffsetDateTime expiresAt
) {
}
