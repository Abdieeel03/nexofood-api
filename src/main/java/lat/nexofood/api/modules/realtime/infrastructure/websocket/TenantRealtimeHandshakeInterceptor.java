package lat.nexofood.api.modules.realtime.infrastructure.websocket;

import lat.nexofood.api.modules.realtime.application.service.RealtimeTicketService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class TenantRealtimeHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ATTR_TENANT_ID = "realtimeTenantId";
    public static final String ATTR_USER_ID = "realtimeUserId";
    public static final String ATTR_STAFF_ROLE = "realtimeStaffRole";

    private final RealtimeTicketService realtimeTicketService;

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes
    ) {
        UUID tenantId = extractTenantId(request.getURI().getPath());
        if (tenantId == null) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }

        String ticket = UriComponentsBuilder.fromUri(request.getURI())
                .build()
                .getQueryParams()
                .getFirst("ticket");

        Optional<RealtimeTicketService.TicketEntry> consumed = realtimeTicketService.consumeTicket(ticket, tenantId);
        if (consumed.isEmpty()) {
            log.debug("Handshake WebSocket rechazado por ticket inválido/ausente para tenant {}", tenantId);
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }

        RealtimeTicketService.TicketEntry entry = consumed.get();
        attributes.put(ATTR_TENANT_ID, entry.tenantId());
        attributes.put(ATTR_USER_ID, entry.userId());
        attributes.put(ATTR_STAFF_ROLE, entry.staffRole());
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception
    ) {
        // Sin acciones posteriores
    }

    private UUID extractTenantId(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String trimmed = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int lastSlash = trimmed.lastIndexOf('/');
        if (lastSlash < 0 || lastSlash >= trimmed.length() - 1) {
            return null;
        }
        String segment = trimmed.substring(lastSlash + 1);
        try {
            return UUID.fromString(segment);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
