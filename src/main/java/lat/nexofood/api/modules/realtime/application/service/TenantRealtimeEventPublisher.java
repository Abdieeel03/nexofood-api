package lat.nexofood.api.modules.realtime.application.service;

import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.realtime.domain.TenantRealtimeEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class TenantRealtimeEventPublisher {

    private final ApplicationEventPublisher applicationEventPublisher;

    public void publish(UUID tenantId, RealtimeTopic topic, String action) {
        publish(tenantId, topic, action, null, null);
    }

    public void publish(
            UUID tenantId,
            RealtimeTopic topic,
            String action,
            UUID entityId,
            Map<String, Object> metadata
    ) {
        if (tenantId == null || topic == null || action == null || action.isBlank()) {
            return;
        }
        publish(
                TenantRealtimeEvent.builder()
                        .tenantId(tenantId)
                        .topic(topic)
                        .action(action)
                        .entityId(entityId)
                        .metadata(metadata)
                        .timestamp(OffsetDateTime.now())
                        .build()
        );
    }

    public void publish(TenantRealtimeEvent event) {
        if (event == null || event.tenantId() == null || event.topic() == null) {
            return;
        }
        TenantRealtimeEvent normalized = event.timestamp() != null
                ? event
                : TenantRealtimeEvent.builder()
                        .tenantId(event.tenantId())
                        .topic(event.topic())
                        .action(event.action())
                        .entityId(event.entityId())
                        .allowedRoles(event.allowedRoles())
                        .targetUserIds(event.targetUserIds())
                        .metadata(event.metadata())
                        .timestamp(OffsetDateTime.now())
                        .build();
        applicationEventPublisher.publishEvent(normalized);
    }
}
