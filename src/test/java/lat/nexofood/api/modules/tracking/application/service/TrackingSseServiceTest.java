package lat.nexofood.api.modules.tracking.application.service;

import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.UnauthorizedException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.store.application.service.customer.CurrentCustomerResolver;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantCustomerId;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.tracking.application.config.TrackingProperties;
import lat.nexofood.api.modules.tracking.domain.DeliveryLocationHistory;
import lat.nexofood.api.modules.tracking.domain.DeliveryTracking;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryLocationHistoryRepository;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryTrackingRepository;
import lat.nexofood.api.modules.tracking.web.dto.request.DriverLocationUpdateRequest;
import lat.nexofood.api.modules.tracking.web.dto.request.TrackingWebhookLocationRequest;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.TrackingStreamTicketResponse;
import lat.nexofood.api.modules.tracking.web.mapper.DeliveryTrackingMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TrackingSseServiceTest {

    @Mock
    private DeliveryTrackingRepository trackingRepository;
    @Mock
    private DeliveryLocationHistoryRepository historyRepository;
    @Mock
    private OrderRepository orderRepository;
    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private TenantAccessService tenantAccessService;
    @Mock
    private CurrentCustomerResolver currentCustomerResolver;
    @Mock
    private TrackingSseService mockSseService;

    private TrackingStreamTicketService ticketService;
    private TrackingSseService sseService;
    private DeliveryTrackingServiceImpl trackingService;

    private Tenant tenant;
    private User driverUser;
    private User customerUser;
    private TenantCustomer tenantCustomer;
    private Order order;

    @BeforeEach
    void setUp() {
        ticketService = new TrackingStreamTicketService();
        sseService = new TrackingSseService();

        TrackingProperties properties = new TrackingProperties();
        properties.setMinPingIntervalSeconds(1);
        EtaProvider etaProvider = new HaversineEtaProvider(properties, null);
        DeliveryTrackingMapper mapper = new DeliveryTrackingMapper(properties);

        trackingService = new DeliveryTrackingServiceImpl(
                trackingRepository,
                historyRepository,
                orderRepository,
                tenantRepository,
                etaProvider,
                properties,
                mapper,
                currentUserProvider,
                tenantAccessService,
                currentCustomerResolver,
                mockSseService,
                ticketService
        );
        trackingService.setWebhookSecret("test-webhook-secret");

        tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .name("Burger Bros")
                .slug("burger-bros")
                .location(GeoUtils.createPoint(-12.1191, -77.0282))
                .isActive(true)
                .build();

        driverUser = User.builder()
                .id(UUID.randomUUID())
                .fullName("Carlos Motorizado")
                .phone("+51999888777")
                .build();

        customerUser = User.builder()
                .id(UUID.randomUUID())
                .fullName("Lucía Cliente")
                .build();

        tenantCustomer = TenantCustomer.builder()
                .id(new TenantCustomerId(tenant.getId(), customerUser.getId()))
                .tenant(tenant)
                .user(customerUser)
                .build();

        order = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .customer(tenantCustomer)
                .deliveryStaff(driverUser)
                .orderNumber("ORD-000099")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.EN_CAMINO)
                .deliveryAddress("Av. Arequipa 4100")
                .deliveryLocation(GeoUtils.createPoint(-12.1040, -77.0315))
                .estimatedDistanceKm(new BigDecimal("1.80"))
                .estimatedDeliveryMinutes(10)
                .build();
    }

    @Test
    @DisplayName("TrackingStreamTicketService emite tickets single-use acotados por tenant/order")
    void ticketServiceEnforcesSingleUseAndScope() {
        TrackingStreamTicketResponse tenantTicket = ticketService.issueTenantTicket(tenant.getId(), driverUser.getId());
        assertNotNull(tenantTicket.ticket());
        assertEquals(30L, tenantTicket.expiresInSeconds());

        // No puede consumirse para otro tenant ni como ticket de orden
        assertTrue(ticketService.consumeTenantTicket(tenantTicket.ticket(), UUID.randomUUID()).isEmpty());
        assertTrue(ticketService.consumeOrderTicket(tenantTicket.ticket(), tenant.getId(), order.getId()).isEmpty());

        // Se consume correctamente una sola vez para el tenant correcto
        TrackingStreamTicketResponse tenantTicket2 = ticketService.issueTenantTicket(tenant.getId(), driverUser.getId());
        assertEquals(Optional.of(driverUser.getId()), ticketService.consumeTenantTicket(tenantTicket2.ticket(), tenant.getId()));
        assertTrue(ticketService.consumeTenantTicket(tenantTicket2.ticket(), tenant.getId()).isEmpty());

        TrackingStreamTicketResponse orderTicket = ticketService.issueOrderTicket(tenant.getId(), order.getId(), customerUser.getId());
        assertTrue(ticketService.consumeOrderTicket(orderTicket.ticket(), tenant.getId(), UUID.randomUUID()).isEmpty());

        TrackingStreamTicketResponse orderTicket2 = ticketService.issueOrderTicket(tenant.getId(), order.getId(), customerUser.getId());
        assertEquals(Optional.of(customerUser.getId()), ticketService.consumeOrderTicket(orderTicket2.ticket(), tenant.getId(), order.getId()));
        assertTrue(ticketService.consumeOrderTicket(orderTicket2.ticket(), tenant.getId(), order.getId()).isEmpty());
    }

    @Test
    @DisplayName("TrackingSseService gestiona suscripciones por tenant y por orden, difunde eventos y respeta límites")
    void sseServiceManagesSubscriptionsAndBroadcasts() {
        sseService.setMaxConnectionsPerTenant(2);
        sseService.setMaxConnectionsPerOrder(1);

        SseEmitter t1 = sseService.subscribeTenant(tenant.getId());
        SseEmitter t2 = sseService.subscribeTenant(tenant.getId());
        SseEmitter t3 = sseService.subscribeTenant(tenant.getId());
        assertNotNull(t1);
        assertNotNull(t2);
        assertNotNull(t3);
        assertTrue(sseService.hasActiveTenantConnections(tenant.getId()));

        SseEmitter o1 = sseService.subscribeOrder(order.getId(), tenant.getId());
        SseEmitter o2 = sseService.subscribeOrder(order.getId(), tenant.getId());
        assertNotNull(o1);
        assertNotNull(o2);
        assertTrue(sseService.hasActiveOrderConnections(order.getId()));
        assertEquals(3, sseService.getTotalActiveConnections());

        DeliveryTrackingResponse payload = DeliveryTrackingResponse.builder()
                .orderId(order.getId())
                .tenantId(tenant.getId())
                .orderStatus(OrderStatus.EN_CAMINO)
                .driverLatitude(-12.1120)
                .driverLongitude(-77.0300)
                .trackingActive(true)
                .build();

        sseService.broadcast(tenant.getId(), order.getId(), payload);
        sseService.sendHeartbeat();
        sseService.shutdown();

        assertEquals(0, sseService.getTotalActiveConnections());
        assertFalse(sseService.hasActiveTenantConnections(tenant.getId()));
        assertFalse(sseService.hasActiveOrderConnections(order.getId()));
    }

    @Test
    @DisplayName("updateDriverLocation, onOrderDispatched y onOrderClosed difunden tracking-update vía SSE")
    void trackingLifecycleBroadcastsSseUpdates() {
        when(orderRepository.findByIdAndTenantId(order.getId(), tenant.getId())).thenReturn(Optional.of(order));
        when(currentUserProvider.getCurrentUserId()).thenReturn(driverUser.getId());
        when(tenantAccessService.getCurrentUserRoleInTenant(tenant.getId()))
                .thenReturn(Optional.of(TenantStaffRole.REPARTIDOR));
        when(trackingRepository.findByOrderIdAndTenantId(order.getId(), tenant.getId()))
                .thenReturn(Optional.empty());
        when(trackingRepository.save(any(DeliveryTracking.class))).thenAnswer(inv -> inv.getArgument(0));
        when(historyRepository.save(any(DeliveryLocationHistory.class))).thenAnswer(inv -> inv.getArgument(0));

        DriverLocationUpdateRequest ping = DriverLocationUpdateRequest.builder()
                .latitude(-12.1120)
                .longitude(-77.0300)
                .speedKmh(25.0)
                .heading(180.0)
                .build();

        DeliveryTrackingResponse updated = trackingService.updateDriverLocation(tenant.getId(), order.getId(), ping);
        verify(mockSseService).broadcast(tenant.getId(), order.getId(), updated);

        trackingService.onOrderDispatched(order);
        verify(mockSseService, times(2)).broadcast(eq(tenant.getId()), eq(order.getId()), any(DeliveryTrackingResponse.class));

        DeliveryTracking activeTracking = DeliveryTracking.builder()
                .orderId(order.getId())
                .order(order)
                .tenant(tenant)
                .driver(driverUser)
                .location(GeoUtils.createPoint(-12.1045, -77.0314))
                .isActive(true)
                .recordedAt(OffsetDateTime.now())
                .build();
        when(trackingRepository.findByOrderIdAndTenantId(order.getId(), tenant.getId()))
                .thenReturn(Optional.of(activeTracking));

        order.setStatus(OrderStatus.ENTREGADO);
        trackingService.onOrderClosed(order);
        verify(mockSseService, times(3)).broadcast(eq(tenant.getId()), eq(order.getId()), any(DeliveryTrackingResponse.class));
    }

    @Test
    @DisplayName("updateDriverLocationFromWebhook autentica con X-Tracking-Secret o Bearer JWT y rechaza credenciales inválidas")
    void webhookAuthenticatesViaSecretOrJwt() {
        TrackingWebhookLocationRequest webhookReq = TrackingWebhookLocationRequest.builder()
                .tenantId(tenant.getId())
                .orderId(order.getId())
                .driverId(driverUser.getId())
                .latitude(-12.1120)
                .longitude(-77.0300)
                .speedKmh(30.0)
                .heading(90.0)
                .build();

        // 1. Secret inválido -> UnauthorizedException
        assertThrows(UnauthorizedException.class, () ->
                trackingService.updateDriverLocationFromWebhook(webhookReq, "wrong-secret")
        );

        // 2. Sin secret y sin JWT -> UnauthorizedException
        when(currentUserProvider.getCurrentEmailOptional()).thenReturn(Optional.empty());
        assertThrows(UnauthorizedException.class, () ->
                trackingService.updateDriverLocationFromWebhook(webhookReq, null)
        );

        // 3. Secret válido -> actualiza y emite SSE
        when(orderRepository.findByIdAndTenantId(order.getId(), tenant.getId())).thenReturn(Optional.of(order));
        when(trackingRepository.findByOrderIdAndTenantId(order.getId(), tenant.getId())).thenReturn(Optional.empty());
        when(trackingRepository.save(any(DeliveryTracking.class))).thenAnswer(inv -> inv.getArgument(0));
        when(historyRepository.save(any(DeliveryLocationHistory.class))).thenAnswer(inv -> inv.getArgument(0));

        DeliveryTrackingResponse resp = trackingService.updateDriverLocationFromWebhook(webhookReq, "test-webhook-secret");
        assertEquals(order.getId(), resp.orderId());
        verify(mockSseService).broadcast(tenant.getId(), order.getId(), resp);

        // 4. driverId distinto al asignado -> ForbiddenException
        TrackingWebhookLocationRequest wrongDriverReq = TrackingWebhookLocationRequest.builder()
                .tenantId(tenant.getId())
                .orderId(order.getId())
                .driverId(UUID.randomUUID())
                .latitude(-12.1120)
                .longitude(-77.0300)
                .build();
        assertThrows(ForbiddenException.class, () ->
                trackingService.updateDriverLocationFromWebhook(wrongDriverReq, "test-webhook-secret")
        );
    }

    @Test
    @DisplayName("subscribeToTenantStream y subscribeToOrderStream validan ticket single-use o Bearer JWT")
    void streamSubscriptionsValidateTicketsAndJwt() {
        SseEmitter expectedEmitter = new SseEmitter();
        when(currentUserProvider.getCurrentUserId()).thenReturn(driverUser.getId());
        when(mockSseService.subscribeTenant(tenant.getId())).thenReturn(expectedEmitter);
        when(mockSseService.subscribeOrder(order.getId(), tenant.getId())).thenReturn(expectedEmitter);
        when(tenantRepository.findBySlug("burger-bros")).thenReturn(Optional.of(tenant));
        when(currentCustomerResolver.resolveBySlug("burger-bros")).thenReturn(tenantCustomer);
        when(orderRepository.findByIdAndTenantIdAndCustomerUserId(order.getId(), tenant.getId(), customerUser.getId()))
                .thenReturn(Optional.of(order));

        // Tenant stream via ticket
        TrackingStreamTicketResponse tenantTicket = trackingService.issueTenantStreamTicket(tenant.getId());
        assertSame(expectedEmitter, trackingService.subscribeToTenantStream(tenant.getId(), tenantTicket.ticket()));
        assertThrows(UnauthorizedException.class, () ->
                trackingService.subscribeToTenantStream(tenant.getId(), tenantTicket.ticket())
        );

        // Order stream via ticket
        TrackingStreamTicketResponse orderTicket = trackingService.issueOrderStreamTicket("burger-bros", order.getId());
        assertSame(expectedEmitter, trackingService.subscribeToOrderStream("burger-bros", order.getId(), orderTicket.ticket()));
        assertThrows(UnauthorizedException.class, () ->
                trackingService.subscribeToOrderStream("burger-bros", order.getId(), orderTicket.ticket())
        );

        // Sin ticket y sin JWT -> UnauthorizedException
        when(currentUserProvider.getCurrentEmailOptional()).thenReturn(Optional.empty());
        assertThrows(UnauthorizedException.class, () ->
                trackingService.subscribeToTenantStream(tenant.getId(), null)
        );
        assertThrows(UnauthorizedException.class, () ->
                trackingService.subscribeToOrderStream("burger-bros", order.getId(), null)
        );
    }

    @Test
    @DisplayName("validateDriverPermission no permite bypass de SUPERADMIN sin rol de tenant ni asignación")
    void validateDriverPermissionDoesNotBypassSuperAdmin() {
        when(orderRepository.findByIdAndTenantId(order.getId(), tenant.getId())).thenReturn(Optional.of(order));
        when(tenantAccessService.getCurrentUserRoleInTenant(tenant.getId())).thenReturn(Optional.empty());
        when(currentUserProvider.getCurrentUserId()).thenReturn(UUID.randomUUID());

        DriverLocationUpdateRequest ping = DriverLocationUpdateRequest.builder()
                .latitude(-12.1120)
                .longitude(-77.0300)
                .build();

        assertThrows(ForbiddenException.class, () ->
                trackingService.updateDriverLocation(tenant.getId(), order.getId(), ping)
        );
        verify(tenantAccessService, never()).isSuperAdmin();
    }
}
