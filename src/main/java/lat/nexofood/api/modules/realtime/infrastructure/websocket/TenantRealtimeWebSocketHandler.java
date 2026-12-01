package lat.nexofood.api.modules.realtime.infrastructure.websocket;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import jakarta.annotation.PreDestroy;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.realtime.domain.TenantRealtimeEvent;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Slf4j
@Component
public class TenantRealtimeWebSocketHandler extends TextWebSocketHandler {

    private static final int MAX_SESSIONS_PER_USER_TENANT = 5;

    private final ObjectMapper objectMapper;
    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<WebSocketSession>> sessionsByTenant =
            new ConcurrentHashMap<>();

    public TenantRealtimeWebSocketHandler() {
        this(createDefaultMapper());
    }

    @Autowired
    public TenantRealtimeWebSocketHandler(@Autowired(required = false) ObjectMapper objectMapper) {
        this.objectMapper = objectMapper != null ? objectMapper : createDefaultMapper();
    }

    private static ObjectMapper createDefaultMapper() {
        return new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        UUID tenantId = getAttribute(session, TenantRealtimeHandshakeInterceptor.ATTR_TENANT_ID, UUID.class);
        UUID userId = getAttribute(session, TenantRealtimeHandshakeInterceptor.ATTR_USER_ID, UUID.class);
        if (tenantId == null || userId == null) {
            closeSilently(session, CloseStatus.POLICY_VIOLATION);
            return;
        }

        CopyOnWriteArrayList<WebSocketSession> tenantSessions =
                sessionsByTenant.computeIfAbsent(tenantId, k -> new CopyOnWriteArrayList<>());
        tenantSessions.add(session);

        List<WebSocketSession> sameUserSessions = tenantSessions.stream()
                .filter(s -> userId.equals(getAttribute(s, TenantRealtimeHandshakeInterceptor.ATTR_USER_ID, UUID.class)))
                .toList();
        if (sameUserSessions.size() > MAX_SESSIONS_PER_USER_TENANT) {
            int excess = sameUserSessions.size() - MAX_SESSIONS_PER_USER_TENANT;
            for (int i = 0; i < excess; i++) {
                WebSocketSession oldest = sameUserSessions.get(i);
                tenantSessions.remove(oldest);
                closeSilently(oldest, CloseStatus.NORMAL);
            }
        }

        Map<String, Object> connectedPayload = new LinkedHashMap<>();
        connectedPayload.put("type", "CONNECTED");
        connectedPayload.put("tenantId", tenantId);
        connectedPayload.put("timestamp", OffsetDateTime.now());
        sendJson(session, connectedPayload);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (message == null || message.getPayload().isBlank()) {
            return;
        }
        try {
            JsonNode node = objectMapper.readTree(message.getPayload());
            if (node != null && node.has("type") && "PING".equalsIgnoreCase(node.get("type").asText())) {
                Map<String, Object> pong = new LinkedHashMap<>();
                pong.put("type", "PONG");
                pong.put("timestamp", OffsetDateTime.now());
                sendJson(session, pong);
            }
        } catch (Exception ex) {
            log.debug("Mensaje WebSocket ignorado: {}", ex.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        removeSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        removeSession(session);
        closeSilently(session, CloseStatus.SERVER_ERROR);
    }

    public void broadcast(TenantRealtimeEvent event) {
        if (event == null || event.tenantId() == null) {
            return;
        }
        CopyOnWriteArrayList<WebSocketSession> sessions = sessionsByTenant.get(event.tenantId());
        if (sessions == null || sessions.isEmpty()) {
            return;
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "EVENT");
        payload.put("topic", event.topic());
        payload.put("action", event.action());
        payload.put("tenantId", event.tenantId());
        if (event.entityId() != null) {
            payload.put("entityId", event.entityId());
        }
        if (event.metadata() != null && !event.metadata().isEmpty()) {
            payload.put("metadata", event.metadata());
        }
        payload.put("timestamp", event.timestamp() != null ? event.timestamp() : OffsetDateTime.now());

        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(payload);
        } catch (Exception ex) {
            log.warn("No se pudo serializar evento WebSocket: {}", ex.getMessage());
            return;
        }

        TextMessage textMessage = new TextMessage(serialized);
        for (WebSocketSession session : sessions) {
            if (!session.isOpen()) {
                removeSession(session);
                continue;
            }
            if (!isSessionEligible(session, event)) {
                continue;
            }
            sendText(session, textMessage);
        }
    }

    @Scheduled(fixedRate = 25_000L)
    public void sendHeartbeats() {
        if (sessionsByTenant.isEmpty()) {
            return;
        }
        Map<String, Object> heartbeat = new LinkedHashMap<>();
        heartbeat.put("type", "HEARTBEAT");
        heartbeat.put("timestamp", OffsetDateTime.now());

        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(heartbeat);
        } catch (Exception ex) {
            return;
        }
        TextMessage message = new TextMessage(serialized);

        for (Map.Entry<UUID, CopyOnWriteArrayList<WebSocketSession>> entry : sessionsByTenant.entrySet()) {
            for (WebSocketSession session : entry.getValue()) {
                if (!session.isOpen()) {
                    removeSession(session);
                    continue;
                }
                sendText(session, message);
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        for (CopyOnWriteArrayList<WebSocketSession> list : sessionsByTenant.values()) {
            for (WebSocketSession session : list) {
                closeSilently(session, CloseStatus.GOING_AWAY);
            }
        }
        sessionsByTenant.clear();
    }

    private boolean isSessionEligible(WebSocketSession session, TenantRealtimeEvent event) {
        TenantStaffRole sessionRole = getAttribute(session, TenantRealtimeHandshakeInterceptor.ATTR_STAFF_ROLE, TenantStaffRole.class);
        UUID sessionUserId = getAttribute(session, TenantRealtimeHandshakeInterceptor.ATTR_USER_ID, UUID.class);

        if (event.topic() == RealtimeTopic.ORDERS
                && sessionRole == TenantStaffRole.MESERO
                && event.metadata() != null
                && "DELIVERY".equals(String.valueOf(event.metadata().get("deliveryType")))) {
            return false;
        }

        boolean isManager = sessionRole == TenantStaffRole.OWNER || sessionRole == TenantStaffRole.ADMIN;

        Set<TenantStaffRole> allowedRoles = event.allowedRoles();
        if (allowedRoles != null && !allowedRoles.isEmpty() && !isManager) {
            if (sessionRole == null || !allowedRoles.contains(sessionRole)) {
                return false;
            }
        }

        Set<UUID> targetUserIds = event.targetUserIds();
        if (targetUserIds != null && !targetUserIds.isEmpty() && !isManager) {
            return sessionUserId != null && targetUserIds.contains(sessionUserId);
        }

        return true;
    }

    private void sendJson(WebSocketSession session, Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            sendText(session, new TextMessage(json));
        } catch (Exception ex) {
            log.debug("No se pudo enviar mensaje WebSocket: {}", ex.getMessage());
        }
    }

    private void sendText(WebSocketSession session, TextMessage textMessage) {
        if (session == null || !session.isOpen()) {
            return;
        }
        try {
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(textMessage);
                }
            }
        } catch (IOException | IllegalStateException ex) {
            log.debug("Cerrando sesión WebSocket tras error de envío: {}", ex.getMessage());
            removeSession(session);
            closeSilently(session, CloseStatus.SERVER_ERROR);
        }
    }

    private void removeSession(WebSocketSession session) {
        if (session == null) {
            return;
        }
        UUID tenantId = getAttribute(session, TenantRealtimeHandshakeInterceptor.ATTR_TENANT_ID, UUID.class);
        if (tenantId == null) {
            return;
        }
        CopyOnWriteArrayList<WebSocketSession> sessions = sessionsByTenant.get(tenantId);
        if (sessions != null) {
            sessions.remove(session);
            if (sessions.isEmpty()) {
                sessionsByTenant.remove(tenantId, sessions);
            }
        }
    }

    private void closeSilently(WebSocketSession session, CloseStatus status) {
        if (session == null) {
            return;
        }
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (IOException ignored) {
        }
    }

    private <T> T getAttribute(WebSocketSession session, String key, Class<T> type) {
        if (session == null || session.getAttributes() == null) {
            return null;
        }
        Object value = session.getAttributes().get(key);
        return type.isInstance(value) ? type.cast(value) : null;
    }
}
