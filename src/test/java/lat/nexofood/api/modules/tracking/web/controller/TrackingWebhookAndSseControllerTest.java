package lat.nexofood.api.modules.tracking.web.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import lat.nexofood.api.common.exception.GlobalExceptionHandler;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import lat.nexofood.api.modules.tracking.web.dto.request.TrackingWebhookLocationRequest;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.TrackingStreamTicketResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(SpringExtension.class)
class TrackingWebhookAndSseControllerTest {

    private DeliveryTrackingService trackingService;
    private TenantAccessService tenantAccessService;
    private DeliveryTrackingController proxiedTrackingController;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        trackingService = mock(DeliveryTrackingService.class);
        tenantAccessService = mock(TenantAccessService.class);

        StaticApplicationContext appContext = new StaticApplicationContext();
        appContext.getBeanFactory().registerSingleton("tenantAccess", tenantAccessService);
        appContext.refresh();

        DefaultMethodSecurityExpressionHandler expressionHandler = new DefaultMethodSecurityExpressionHandler();
        expressionHandler.setApplicationContext(appContext);

        PreAuthorizeAuthorizationManager authorizationManager = new PreAuthorizeAuthorizationManager();
        authorizationManager.setExpressionHandler(expressionHandler);

        AuthorizationManagerBeforeMethodInterceptor interceptor =
                AuthorizationManagerBeforeMethodInterceptor.preAuthorize(authorizationManager);

        AspectJProxyFactory factory = new AspectJProxyFactory(new DeliveryTrackingController(trackingService));
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        proxiedTrackingController = (DeliveryTrackingController) factory.getProxy();

        mockMvc = MockMvcBuilders.standaloneSetup(
                        proxiedTrackingController,
                        new StorefrontTrackingController(trackingService),
                        new TrackingWebhookController(trackingService)
                )
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("TrackingWebhookController: ingesta coordenadas con X-Tracking-Secret")
    void webhookIngestsLocation() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID driverId = UUID.randomUUID();

        TrackingWebhookLocationRequest req = TrackingWebhookLocationRequest.builder()
                .tenantId(tenantId)
                .orderId(orderId)
                .driverId(driverId)
                .latitude(-12.1120)
                .longitude(-77.0300)
                .speedKmh(28.0)
                .heading(180.0)
                .build();

        DeliveryTrackingResponse resp = DeliveryTrackingResponse.builder()
                .orderId(orderId)
                .tenantId(tenantId)
                .orderStatus(OrderStatus.EN_CAMINO)
                .driverLatitude(-12.1120)
                .driverLongitude(-77.0300)
                .trackingActive(true)
                .build();

        when(trackingService.updateDriverLocationFromWebhook(any(), eq("dev-tracking-webhook-secret")))
                .thenReturn(resp);

        mockMvc.perform(post("/api/v1/webhooks/tracking/location")
                        .header("X-Tracking-Secret", "dev-tracking-webhook-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.orderId").value(orderId.toString()));
    }

    @Test
    @DisplayName("Endpoints SSE de tracking: tickets y streams para tenant y storefront")
    void trackingSseTicketsAndStreamsWork() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        // REPARTIDOR no puede emitir ticket de flota del restaurante
        when(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN))
                .thenReturn(false);
        assertThrows(AccessDeniedException.class, () -> proxiedTrackingController.createTenantStreamTicket(tenantId));

        // OWNER/ADMIN sí puede emitir ticket de flota
        when(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN))
                .thenReturn(true);
        TrackingStreamTicketResponse ticketResp = TrackingStreamTicketResponse.builder()
                .ticket("abc-ticket")
                .expiresInSeconds(30L)
                .expiresAt(OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(30))
                .build();

        when(trackingService.issueTenantStreamTicket(tenantId)).thenReturn(ticketResp);
        when(trackingService.subscribeToTenantStream(tenantId, "abc-ticket")).thenReturn(new SseEmitter());
        when(trackingService.issueOrderStreamTicket("burger-bros", orderId)).thenReturn(ticketResp);
        when(trackingService.subscribeToOrderStream("burger-bros", orderId, "abc-ticket")).thenReturn(new SseEmitter());

        mockMvc.perform(post("/api/v1/tenants/" + tenantId + "/tracking/stream-ticket"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticket").value("abc-ticket"));

        mockMvc.perform(get("/api/v1/tenants/" + tenantId + "/tracking/stream")
                        .param("ticket", "abc-ticket"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"));

        mockMvc.perform(post("/api/v1/store/burger-bros/orders/" + orderId + "/tracking/stream-ticket"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticket").value("abc-ticket"));

        mockMvc.perform(get("/api/v1/store/burger-bros/orders/" + orderId + "/tracking/stream")
                        .param("ticket", "abc-ticket"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Accel-Buffering", "no"));
    }
}
