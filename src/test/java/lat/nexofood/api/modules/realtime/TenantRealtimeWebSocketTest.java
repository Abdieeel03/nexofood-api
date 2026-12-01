package lat.nexofood.api.modules.realtime;

import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.realtime.application.service.RealtimeTicketService;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.realtime.domain.TenantRealtimeEvent;
import lat.nexofood.api.modules.realtime.infrastructure.websocket.TenantRealtimeHandshakeInterceptor;
import lat.nexofood.api.modules.realtime.infrastructure.websocket.TenantRealtimeWebSocketHandler;
import lat.nexofood.api.modules.realtime.web.dto.RealtimeTicketResponse;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TenantRealtimeWebSocketTest {

    @Test
    @DisplayName("Ticket efímero debe consumirse una sola vez y validar tenantId")
    void ticketShouldBeSingleUseAndTenantBound() {
        CurrentUserProvider currentUserProvider = mock(CurrentUserProvider.class);
        TenantAccessService tenantAccessService = mock(TenantAccessService.class);
        RealtimeTicketService ticketService = new RealtimeTicketService(currentUserProvider, tenantAccessService);

        UUID tenantId = UUID.randomUUID();
        UUID otherTenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        when(currentUserProvider.getCurrentUserId()).thenReturn(userId);
        when(tenantAccessService.isSuperAdmin()).thenReturn(false);
        when(tenantAccessService.getCurrentUserRoleInTenant(tenantId)).thenReturn(Optional.of(TenantStaffRole.MESERO));

        RealtimeTicketResponse issued = ticketService.issueTicket(tenantId);
        assertNotNull(issued.ticket());
        assertTrue(issued.expiresInSeconds() >= 10);

        // Tenant incorrecto consume/descarta o rechaza
        assertTrue(ticketService.consumeTicket(issued.ticket(), otherTenantId).isEmpty());

        // Nuevo ticket con tenant correcto funciona exactamente una vez
        RealtimeTicketResponse validIssued = ticketService.issueTicket(tenantId);
        Optional<RealtimeTicketService.TicketEntry> consumed = ticketService.consumeTicket(validIssued.ticket(), tenantId);
        assertTrue(consumed.isPresent());
        assertEquals(userId, consumed.get().userId());
        assertEquals(tenantId, consumed.get().tenantId());
        assertEquals(TenantStaffRole.MESERO, consumed.get().staffRole());

        // Reutilización rechazada
        assertTrue(ticketService.consumeTicket(validIssued.ticket(), tenantId).isEmpty());
    }

    @Test
    @DisplayName("HandshakeInterceptor rechaza tickets faltantes o inválidos y acepta tickets válidos")
    void handshakeInterceptorShouldValidateTicket() {
        RealtimeTicketService ticketService = new RealtimeTicketService(
                mock(CurrentUserProvider.class),
                mock(TenantAccessService.class)
        );
        TenantRealtimeHandshakeInterceptor interceptor = new TenantRealtimeHandshakeInterceptor(ticketService);

        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        // Ticket inválido -> 401
        ServerHttpRequest badRequest = mock(ServerHttpRequest.class);
        ServerHttpResponse badResponse = mock(ServerHttpResponse.class);
        when(badRequest.getURI()).thenReturn(URI.create("ws://localhost:8080/api/v1/ws/tenants/" + tenantId + "?ticket=invalid"));
        Map<String, Object> badAttrs = new HashMap<>();

        boolean rejected = interceptor.beforeHandshake(badRequest, badResponse, mock(WebSocketHandler.class), badAttrs);
        assertFalse(rejected);
        verify(badResponse).setStatusCode(HttpStatus.UNAUTHORIZED);
        assertTrue(badAttrs.isEmpty());

        // Tenant inválido en path -> 400
        ServerHttpRequest badPathRequest = mock(ServerHttpRequest.class);
        ServerHttpResponse badPathResponse = mock(ServerHttpResponse.class);
        when(badPathRequest.getURI()).thenReturn(URI.create("ws://localhost:8080/api/v1/ws/tenants/not-a-uuid?ticket=abc"));
        assertFalse(interceptor.beforeHandshake(badPathRequest, badPathResponse, mock(WebSocketHandler.class), new HashMap<>()));
        verify(badPathResponse).setStatusCode(HttpStatus.BAD_REQUEST);

        // Ticket válido -> true + atributos populados
        RealtimeTicketResponse issued = ticketService.issueTicketFor(userId, tenantId, TenantStaffRole.COCINERO);
        ServerHttpRequest validRequest = mock(ServerHttpRequest.class);
        ServerHttpResponse validResponse = mock(ServerHttpResponse.class);
        when(validRequest.getURI()).thenReturn(
                URI.create("ws://localhost:8080/api/v1/ws/tenants/" + tenantId + "?ticket=" + issued.ticket())
        );
        Map<String, Object> validAttrs = new HashMap<>();

        boolean accepted = interceptor.beforeHandshake(validRequest, validResponse, mock(WebSocketHandler.class), validAttrs);
        assertTrue(accepted);
        assertEquals(tenantId, validAttrs.get(TenantRealtimeHandshakeInterceptor.ATTR_TENANT_ID));
        assertEquals(userId, validAttrs.get(TenantRealtimeHandshakeInterceptor.ATTR_USER_ID));
        assertEquals(TenantStaffRole.COCINERO, validAttrs.get(TenantRealtimeHandshakeInterceptor.ATTR_STAFF_ROLE));
    }

    @Test
    @DisplayName("WebSocketHandler responde PONG, filtra DELIVERY para MESERO y respeta roles/destinatarios")
    void webSocketHandlerShouldHandlePingAndFilterBroadcasts() throws Exception {
        TenantRealtimeWebSocketHandler handler = new TenantRealtimeWebSocketHandler();
        UUID tenantId = UUID.randomUUID();
        UUID ownerUserId = UUID.randomUUID();
        UUID waiterUserId = UUID.randomUUID();
        UUID driverUserId = UUID.randomUUID();

        WebSocketSession ownerSession = mockSession("owner-1", tenantId, ownerUserId, TenantStaffRole.OWNER);
        WebSocketSession waiterSession = mockSession("waiter-1", tenantId, waiterUserId, TenantStaffRole.MESERO);
        WebSocketSession driverSession = mockSession("driver-1", tenantId, driverUserId, TenantStaffRole.REPARTIDOR);

        handler.afterConnectionEstablished(ownerSession);
        handler.afterConnectionEstablished(waiterSession);
        handler.afterConnectionEstablished(driverSession);

        // PING -> PONG
        handler.handleMessage(waiterSession, new TextMessage("{\"type\":\"PING\"}"));
        ArgumentCaptor<TextMessage> waiterInitialCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(waiterSession, times(2)).sendMessage(waiterInitialCaptor.capture());
        List<String> waiterPayloads = waiterInitialCaptor.getAllValues().stream().map(TextMessage::getPayload).toList();
        assertTrue(waiterPayloads.get(0).contains("\"type\":\"CONNECTED\""));
        assertTrue(waiterPayloads.get(1).contains("\"type\":\"PONG\""));

        // Evento ORDER con deliveryType=DELIVERY -> debe ir al OWNER y REPARTIDOR, pero NO al MESERO
        handler.broadcast(TenantRealtimeEvent.builder()
                .tenantId(tenantId)
                .topic(RealtimeTopic.ORDERS)
                .action("ORDER_CREATED")
                .entityId(UUID.randomUUID())
                .metadata(Map.of("deliveryType", "DELIVERY"))
                .build());

        verify(ownerSession, times(2)).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class)); // CONNECTED + ORDER_CREATED
        verify(driverSession, times(2)).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class)); // CONNECTED + ORDER_CREATED
        verify(waiterSession, times(2)).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class)); // solo CONNECTED + PONG

        // Evento ORDER con deliveryType=DINE_IN -> sí debe llegar al MESERO
        handler.broadcast(TenantRealtimeEvent.builder()
                .tenantId(tenantId)
                .topic(RealtimeTopic.ORDERS)
                .action("ORDER_CREATED")
                .entityId(UUID.randomUUID())
                .metadata(Map.of("deliveryType", "DINE_IN"))
                .build());

        ArgumentCaptor<TextMessage> waiterAfterDineIn = ArgumentCaptor.forClass(TextMessage.class);
        verify(waiterSession, times(3)).sendMessage(waiterAfterDineIn.capture());
        assertTrue(waiterAfterDineIn.getValue().getPayload().contains("DINE_IN"));

        // Evento DISPATCH dirigido solo a driverUserId y allowedRoles={REPARTIDOR} -> llega a driver y OWNER, no a waiter
        handler.broadcast(TenantRealtimeEvent.builder()
                .tenantId(tenantId)
                .topic(RealtimeTopic.DISPATCH)
                .action("OFFER_CREATED")
                .entityId(UUID.randomUUID())
                .allowedRoles(Set.of(TenantStaffRole.REPARTIDOR))
                .targetUserIds(Set.of(driverUserId))
                .build());

        verify(ownerSession, times(4)).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));
        verify(driverSession, atLeastOnce()).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));
        verify(waiterSession, times(3)).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class)); // sigue en 3

        handler.afterConnectionClosed(waiterSession, org.springframework.web.socket.CloseStatus.NORMAL);
        verify(waiterSession, never()).close();
    }

    private WebSocketSession mockSession(String id, UUID tenantId, UUID userId, TenantStaffRole role) {
        WebSocketSession session = mock(WebSocketSession.class);
        Map<String, Object> attrs = new HashMap<>();
        attrs.put(TenantRealtimeHandshakeInterceptor.ATTR_TENANT_ID, tenantId);
        attrs.put(TenantRealtimeHandshakeInterceptor.ATTR_USER_ID, userId);
        attrs.put(TenantRealtimeHandshakeInterceptor.ATTR_STAFF_ROLE, role);
        when(session.getId()).thenReturn(id);
        when(session.getAttributes()).thenReturn(attrs);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
