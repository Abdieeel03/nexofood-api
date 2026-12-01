package lat.nexofood.api.modules.realtime.web.dto;

import lombok.Builder;

import java.time.OffsetDateTime;

@Builder
public record RealtimeTicketResponse(
        String ticket,
        OffsetDateTime expiresAt,
        long expiresInSeconds
) {}
