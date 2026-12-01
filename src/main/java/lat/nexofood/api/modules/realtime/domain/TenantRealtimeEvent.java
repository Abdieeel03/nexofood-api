package lat.nexofood.api.modules.realtime.domain;

import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lombok.Builder;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Builder
public record TenantRealtimeEvent(
        UUID tenantId,
        RealtimeTopic topic,
        String action,
        UUID entityId,
        Set<TenantStaffRole> allowedRoles,
        Set<UUID> targetUserIds,
        Map<String, Object> metadata,
        OffsetDateTime timestamp
) {}
