package lat.nexofood.api.modules.tracking.application.service;

import jakarta.annotation.PreDestroy;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.TrackingSseConnectedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Service
public class TrackingSseService {

    public static final String EVENT_CONNECTED = "connected";
    public static final String EVENT_TRACKING_UPDATE = "tracking-update";
    public static final long DEFAULT_RECONNECT_TIME_MS = 3000L;

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByTenant = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();

    @Value("${app.tracking.sse.timeout-ms:1800000}")
    private long emitterTimeoutMs = 1_800_000L;

    @Value("${app.tracking.sse.max-connections-per-tenant:10}")
    private int maxConnectionsPerTenant = 10;

    @Value("${app.tracking.sse.max-connections-per-order:5}")
    private int maxConnectionsPerOrder = 5;

    public SseEmitter subscribeTenant(UUID tenantId) {
        TrackingSseConnectedEvent connectedEvent = TrackingSseConnectedEvent.builder()
                .status("CONNECTED")
                .scope("TENANT")
                .tenantId(tenantId)
                .connectedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .build();
        return registerEmitter(emittersByTenant, tenantId, maxConnectionsPerTenant, connectedEvent);
    }

    public SseEmitter subscribeOrder(UUID orderId, UUID tenantId) {
        TrackingSseConnectedEvent connectedEvent = TrackingSseConnectedEvent.builder()
                .status("CONNECTED")
                .scope("ORDER")
                .tenantId(tenantId)
                .orderId(orderId)
                .connectedAt(OffsetDateTime.now(ZoneOffset.UTC))
                .build();
        return registerEmitter(emittersByOrder, orderId, maxConnectionsPerOrder, connectedEvent);
    }

    public void broadcast(UUID tenantId, UUID orderId, DeliveryTrackingResponse response) {
        if (response == null) {
            return;
        }
        if (tenantId != null) {
            sendUpdateToBucket(emittersByTenant, tenantId, response);
        }
        if (orderId != null) {
            sendUpdateToBucket(emittersByOrder, orderId, response);
        }
    }

    public boolean hasActiveTenantConnections(UUID tenantId) {
        return hasActiveConnections(emittersByTenant, tenantId);
    }

    public boolean hasActiveOrderConnections(UUID orderId) {
        return hasActiveConnections(emittersByOrder, orderId);
    }

    public int getTotalActiveConnections() {
        int tenantCount = emittersByTenant.values().stream().mapToInt(List::size).sum();
        int orderCount = emittersByOrder.values().stream().mapToInt(List::size).sum();
        return tenantCount + orderCount;
    }

    public void setMaxConnectionsPerTenant(int maxConnectionsPerTenant) {
        this.maxConnectionsPerTenant = maxConnectionsPerTenant;
    }

    public void setMaxConnectionsPerOrder(int maxConnectionsPerOrder) {
        this.maxConnectionsPerOrder = maxConnectionsPerOrder;
    }

    @Scheduled(fixedDelayString = "${app.tracking.sse.heartbeat-interval-ms:25000}")
    public void sendHeartbeat() {
        sendHeartbeatToMap(emittersByTenant);
        sendHeartbeatToMap(emittersByOrder);
    }

    @PreDestroy
    public void shutdown() {
        shutdownMap(emittersByTenant);
        shutdownMap(emittersByOrder);
    }

    private SseEmitter registerEmitter(
            ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap,
            UUID key,
            int maxConnections,
            TrackingSseConnectedEvent connectedEvent
    ) {
        SseEmitter emitter = new SseEmitter(emitterTimeoutMs);
        CopyOnWriteArrayList<SseEmitter> emitters =
                bucketMap.computeIfAbsent(key, ignored -> new CopyOnWriteArrayList<>());

        int maxAllowed = Math.max(1, maxConnections);
        while (emitters.size() >= maxAllowed) {
            SseEmitter oldest = emitters.remove(0);
            completeSilently(oldest);
        }

        emitters.add(emitter);

        emitter.onCompletion(() -> removeEmitter(bucketMap, key, emitter));
        emitter.onTimeout(() -> {
            removeEmitter(bucketMap, key, emitter);
            completeSilently(emitter);
        });
        emitter.onError(ex -> {
            log.debug("Error en conexión SSE de tracking para {}: {}", key, ex.getMessage());
            removeEmitter(bucketMap, key, emitter);
            completeSilently(emitter);
        });

        try {
            emitter.send(SseEmitter.event()
                    .name(EVENT_CONNECTED)
                    .reconnectTime(DEFAULT_RECONNECT_TIME_MS)
                    .data(connectedEvent, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException ex) {
            log.debug("No se pudo enviar evento inicial SSE de tracking para {}: {}", key, ex.getMessage());
            removeEmitter(bucketMap, key, emitter);
            completeSilently(emitter);
        }

        return emitter;
    }

    private void sendUpdateToBucket(
            ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap,
            UUID key,
            DeliveryTrackingResponse response
    ) {
        CopyOnWriteArrayList<SseEmitter> emitters = bucketMap.get(key);
        if (emitters == null || emitters.isEmpty()) {
            return;
        }

        for (SseEmitter emitter : emitters) {
            try {
                SseEmitter.SseEventBuilder builder = SseEmitter.event()
                        .name(EVENT_TRACKING_UPDATE)
                        .data(response, MediaType.APPLICATION_JSON);
                if (response.orderId() != null) {
                    builder.id(response.orderId().toString());
                }
                emitter.send(builder);
            } catch (IOException | IllegalStateException ex) {
                log.debug("Descartando conexión SSE de tracking cerrada para {}: {}", key, ex.getMessage());
                removeEmitter(bucketMap, key, emitter);
                completeSilently(emitter);
            }
        }
    }

    private void sendHeartbeatToMap(ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap) {
        for (Map.Entry<UUID, CopyOnWriteArrayList<SseEmitter>> entry : bucketMap.entrySet()) {
            UUID key = entry.getKey();
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("keep-alive"));
                } catch (IOException | IllegalStateException ex) {
                    removeEmitter(bucketMap, key, emitter);
                    completeSilently(emitter);
                }
            }
        }
    }

    private void shutdownMap(ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap) {
        for (CopyOnWriteArrayList<SseEmitter> emitters : bucketMap.values()) {
            for (SseEmitter emitter : emitters) {
                completeSilently(emitter);
            }
        }
        bucketMap.clear();
    }

    private boolean hasActiveConnections(
            ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap,
            UUID key
    ) {
        if (key == null) {
            return false;
        }
        List<SseEmitter> emitters = bucketMap.get(key);
        return emitters != null && !emitters.isEmpty();
    }

    private void removeEmitter(
            ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>> bucketMap,
            UUID key,
            SseEmitter emitter
    ) {
        CopyOnWriteArrayList<SseEmitter> emitters = bucketMap.get(key);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                bucketMap.remove(key, emitters);
            }
        }
    }

    private void completeSilently(SseEmitter emitter) {
        if (emitter == null) {
            return;
        }
        try {
            emitter.complete();
        } catch (Exception ignored) {
        }
    }
}
