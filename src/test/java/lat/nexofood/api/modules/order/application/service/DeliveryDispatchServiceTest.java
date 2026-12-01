package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.notification.web.dto.request.InvitationActionType;
import lat.nexofood.api.modules.order.domain.DeliveryOffer;
import lat.nexofood.api.modules.order.domain.DeliveryOfferStatus;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.DeliveryOfferRepository;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.order.web.dto.response.DeliveryOfferResponse;
import lat.nexofood.api.modules.order.web.dto.response.DriverAvailabilityResponse;
import lat.nexofood.api.modules.order.web.dto.response.DriverOrderResponse;
import lat.nexofood.api.modules.order.web.mapper.DriverOrderMapper;
import lat.nexofood.api.modules.order.web.mapper.OrderItemMapper;
import lat.nexofood.api.modules.order.web.mapper.OrderMapper;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantMember;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryTrackingRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeliveryDispatchServiceTest {

    private OrderRepository orderRepository;
    private TenantMemberRepository tenantMemberRepository;
    private DeliveryOfferRepository deliveryOfferRepository;
    private DeliveryTrackingRepository deliveryTrackingRepository;
    private NotificationService notificationService;
    private DeliveryTrackingService deliveryTrackingService;
    private CurrentUserProvider currentUserProvider;
    private TenantAccessService tenantAccessService;
    private OrderService orderService;
    private DeliveryDispatchServiceImpl dispatchService;
    private DriverOrderServiceImpl driverOrderService;

    private UUID tenantId;
    private Tenant tenant;
    private User nearDriverUser;
    private User farDriverUser;
    private TenantMember nearDriverMember;
    private TenantMember farDriverMember;

    @BeforeEach
    void setUp() {
        orderRepository = mock(OrderRepository.class);
        tenantMemberRepository = mock(TenantMemberRepository.class);
        deliveryOfferRepository = mock(DeliveryOfferRepository.class);
        deliveryTrackingRepository = mock(DeliveryTrackingRepository.class);
        notificationService = mock(NotificationService.class);
        deliveryTrackingService = mock(DeliveryTrackingService.class);
        currentUserProvider = mock(CurrentUserProvider.class);
        tenantAccessService = mock(TenantAccessService.class);
        orderService = mock(OrderService.class);

        OrderMapper orderMapper = new OrderMapper(new OrderItemMapper());
        DriverOrderMapper driverOrderMapper = new DriverOrderMapper();

        dispatchService = new DeliveryDispatchServiceImpl(
                orderRepository,
                tenantMemberRepository,
                deliveryOfferRepository,
                deliveryTrackingRepository,
                notificationService,
                deliveryTrackingService,
                currentUserProvider,
                orderMapper
        );
        driverOrderService = new DriverOrderServiceImpl(
                orderRepository,
                orderService,
                driverOrderMapper,
                currentUserProvider,
                tenantAccessService,
                notificationService
        );

        tenantId = UUID.randomUUID();
        tenant = Tenant.builder()
                .id(tenantId)
                .name("NexoGrill")
                .slug("nexogrill")
                .location(GeoUtils.createPoint(-12.0464, -77.0428))
                .build();

        nearDriverUser = User.builder()
                .id(UUID.randomUUID())
                .fullName("Carlos Cercano")
                .email("carlos@nexofood.lat")
                .build();
        farDriverUser = User.builder()
                .id(UUID.randomUUID())
                .fullName("Lucía Lejana")
                .email("lucia@nexofood.lat")
                .build();

        nearDriverMember = TenantMember.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .user(nearDriverUser)
                .role(TenantStaffRole.REPARTIDOR)
                .isActive(true)
                .isAvailable(true)
                .lastKnownLocation(GeoUtils.createPoint(-12.0470, -77.0430))
                .build();

        farDriverMember = TenantMember.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .user(farDriverUser)
                .role(TenantStaffRole.REPARTIDOR)
                .isActive(true)
                .isAvailable(true)
                .lastKnownLocation(GeoUtils.createPoint(-12.0900, -77.0800))
                .build();

        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));
        when(deliveryOfferRepository.save(any(DeliveryOffer.class))).thenAnswer(inv -> {
            DeliveryOffer offer = inv.getArgument(0);
            if (offer.getId() == null) {
                offer.setId(UUID.randomUUID());
            }
            return offer;
        });
        when(deliveryTrackingRepository.findAllByTenantIdAndIsActiveTrueOrderByUpdatedAtDesc(tenantId))
                .thenReturn(List.of());
    }

    @Test
    @DisplayName("TAKEAWAY y DINE_IN siempre resuelven NO_REPARTO")
    void nonDeliveryOrdersAlwaysResolveNoReparto() {
        Order takeaway = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .deliveryType(DeliveryType.TAKEAWAY)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .build();
        Order dineIn = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .deliveryType(DeliveryType.DINE_IN)
                .status(OrderStatus.ENTREGADO)
                .build();

        assertEquals(DeliveryStatus.NO_REPARTO, OrderMapper.resolveDeliveryStatus(takeaway));
        assertEquals(DeliveryStatus.NO_REPARTO, OrderMapper.resolveDeliveryStatus(dineIn));
    }

    @Test
    @DisplayName("Al llegar a LISTO_PARA_ENTREGA autoasigna al primer repartidor libre disponible y pasa a ESPERANDO_REPARTIDOR")
    void autoAssignsFirstFreeAvailableDriver() {
        Order order = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .orderNumber("ORD-101")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryStatus(DeliveryStatus.PENDIENTE_ASIGNACION)
                .deliveryAddress("Av. Larco 456")
                .build();

        when(tenantMemberRepository.findAllByTenantIdAndRole(tenantId, TenantStaffRole.REPARTIDOR))
                .thenReturn(List.of(farDriverMember, nearDriverMember));
        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(nearDriverUser.getId()), anyCollection()))
                .thenReturn(0L);
        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(farDriverUser.getId()), anyCollection()))
                .thenReturn(1L);

        dispatchService.onOrderReadyForDelivery(order);

        assertEquals(nearDriverUser, order.getDeliveryStaff());
        assertEquals(DeliveryStatus.ESPERANDO_REPARTIDOR, order.getDeliveryStatus());
        verify(notificationService).createNotification(
                eq(nearDriverUser),
                eq(tenant),
                any(),
                any(),
                any(),
                eq(false),
                any(),
                eq(order.getId()),
                any(),
                any()
        );
    }

    @Test
    @DisplayName("Si todos los disponibles están ocupados envía oferta al más cercano; al rechazar salta al siguiente y al aceptar asigna")
    void queueOfferCascadesOnRejectAndAssignsOnAccept() {
        Order order = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .orderNumber("ORD-202")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR)
                .deliveryAddress("Av. Benavides 999")
                .build();

        when(tenantMemberRepository.findAllByTenantIdAndRole(tenantId, TenantStaffRole.REPARTIDOR))
                .thenReturn(List.of(farDriverMember, nearDriverMember));
        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(nearDriverUser.getId()), anyCollection()))
                .thenReturn(1L);
        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(farDriverUser.getId()), anyCollection()))
                .thenReturn(1L);
        when(deliveryOfferRepository.existsByOrderIdAndDriverIdAndStatusIn(eq(order.getId()), any(), anyCollection()))
                .thenReturn(false);

        dispatchService.onOrderReadyForDelivery(order);

        assertNull(order.getDeliveryStaff());
        ArgumentCaptor<DeliveryOffer> offerCaptor = ArgumentCaptor.forClass(DeliveryOffer.class);
        verify(deliveryOfferRepository).save(offerCaptor.capture());
        DeliveryOffer firstOffer = offerCaptor.getValue();
        assertEquals(nearDriverUser.getId(), firstOffer.getDriver().getId());
        assertEquals(DeliveryOfferStatus.PENDING, firstOffer.getStatus());

        // Simula rechazo del repartidor más cercano -> debe enviar oferta al siguiente más cercano
        when(currentUserProvider.getCurrentUserId()).thenReturn(nearDriverUser.getId());
        when(deliveryOfferRepository.findByIdAndTenantId(firstOffer.getId(), tenantId))
                .thenReturn(Optional.of(firstOffer));
        when(orderRepository.findByIdAndTenantIdForUpdate(order.getId(), tenantId))
                .thenReturn(Optional.of(order));
        when(deliveryOfferRepository.existsByOrderIdAndDriverIdAndStatusIn(eq(order.getId()), eq(nearDriverUser.getId()), anyCollection()))
                .thenReturn(true);
        when(deliveryOfferRepository.existsByOrderIdAndDriverIdAndStatusIn(eq(order.getId()), eq(farDriverUser.getId()), anyCollection()))
                .thenReturn(false);

        DeliveryOfferResponse rejectedResp = dispatchService.respondToOffer(
                tenantId,
                firstOffer.getId(),
                InvitationActionType.REJECT
        );
        assertEquals(DeliveryOfferStatus.REJECTED, rejectedResp.status());

        ArgumentCaptor<DeliveryOffer> allSavedOffers = ArgumentCaptor.forClass(DeliveryOffer.class);
        verify(deliveryOfferRepository, org.mockito.Mockito.atLeast(3)).save(allSavedOffers.capture());
        DeliveryOffer secondOffer = allSavedOffers.getAllValues().stream()
                .filter(o -> o.getDriver().getId().equals(farDriverUser.getId()))
                .findFirst()
                .orElse(null);
        assertNotNull(secondOffer);
        assertEquals(DeliveryOfferStatus.PENDING, secondOffer.getStatus());

        // El segundo repartidor acepta -> se asigna la orden
        when(currentUserProvider.getCurrentUserId()).thenReturn(farDriverUser.getId());
        when(deliveryOfferRepository.findByIdAndTenantId(secondOffer.getId(), tenantId))
                .thenReturn(Optional.of(secondOffer));
        when(tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, farDriverUser.getId()))
                .thenReturn(Optional.of(farDriverMember));

        DeliveryOfferResponse acceptedResp = dispatchService.respondToOffer(
                tenantId,
                secondOffer.getId(),
                InvitationActionType.ACCEPT
        );
        assertEquals(DeliveryOfferStatus.ACCEPTED, acceptedResp.status());
        assertEquals(farDriverUser, order.getDeliveryStaff());
    }

    @Test
    @DisplayName("Repartidor no puede ponerse No disponible mientras tenga un reparto asignado")
    void driverCannotBecomeUnavailableWithActiveDelivery() {
        when(currentUserProvider.getCurrentUserId()).thenReturn(nearDriverUser.getId());
        when(tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, nearDriverUser.getId()))
                .thenReturn(Optional.of(nearDriverMember));
        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(nearDriverUser.getId()), anyCollection()))
                .thenReturn(1L);

        assertThrows(BadRequestException.class,
                () -> dispatchService.updateDriverAvailability(tenantId, false));

        when(orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(eq(tenantId), eq(nearDriverUser.getId()), anyCollection()))
                .thenReturn(0L);
        DriverAvailabilityResponse updated = dispatchService.updateDriverAvailability(tenantId, false);
        assertFalse(updated.isAvailable());
    }

    @Test
    @DisplayName("Transiciones paso a paso tipo inDrive: ESPERANDO_REPARTIDOR -> REPARTIDOR_LLEGO -> EN_CAMINO -> ENTREGADO")
    void driverStepByStepDeliveryTransitions() {
        Order order = Order.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .orderNumber("ORD-303")
                .deliveryType(DeliveryType.DELIVERY)
                .deliveryStaff(nearDriverUser)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR)
                .build();

        when(tenantAccessService.isSuperAdmin()).thenReturn(false);
        when(tenantAccessService.getCurrentUserRoleInTenant(tenantId))
                .thenReturn(Optional.of(TenantStaffRole.REPARTIDOR));
        when(currentUserProvider.getCurrentUserId()).thenReturn(nearDriverUser.getId());
        when(orderRepository.findByIdAndTenantIdForUpdate(order.getId(), tenantId))
                .thenReturn(Optional.of(order));
        when(orderRepository.findByIdAndTenantId(order.getId(), tenantId))
                .thenReturn(Optional.of(order));

        // 1. No puede pasar directo a EN_CAMINO sin haber marcado REPARTIDOR_LLEGO
        assertThrows(BadRequestException.class,
                () -> driverOrderService.updateDeliveryStatus(tenantId, order.getId(), DeliveryStatus.EN_CAMINO));

        // 2. Marca "Ya llegué al local" -> REPARTIDOR_LLEGO
        DriverOrderResponse arrived = driverOrderService.updateDeliveryStatus(
                tenantId,
                order.getId(),
                DeliveryStatus.REPARTIDOR_LLEGO
        );
        assertEquals(DeliveryStatus.REPARTIDOR_LLEGO, arrived.deliveryStatus());
        assertNotNull(order.getArrivedAtStoreAt());

        // 3. Marca "Recibí el pedido" -> sincroniza OrderStatus.EN_CAMINO y DeliveryStatus.EN_CAMINO
        when(orderService.updateStatus(tenantId, order.getId(), OrderStatus.EN_CAMINO)).thenAnswer(inv -> {
            order.setStatus(OrderStatus.EN_CAMINO);
            order.setDeliveryStatus(DeliveryStatus.EN_CAMINO);
            return null;
        });
        DriverOrderResponse onRoute = driverOrderService.updateDeliveryStatus(
                tenantId,
                order.getId(),
                DeliveryStatus.EN_CAMINO
        );
        assertEquals(OrderStatus.EN_CAMINO, onRoute.status());
        assertEquals(DeliveryStatus.EN_CAMINO, onRoute.deliveryStatus());

        // 4. Marca "Entregado" -> sincroniza OrderStatus.ENTREGADO y DeliveryStatus.ENTREGADO
        when(orderService.updateStatus(tenantId, order.getId(), OrderStatus.ENTREGADO)).thenAnswer(inv -> {
            order.setStatus(OrderStatus.ENTREGADO);
            order.setDeliveryStatus(DeliveryStatus.ENTREGADO);
            return null;
        });
        DriverOrderResponse delivered = driverOrderService.updateDeliveryStatus(
                tenantId,
                order.getId(),
                DeliveryStatus.ENTREGADO
        );
        assertEquals(OrderStatus.ENTREGADO, delivered.status());
        assertEquals(DeliveryStatus.ENTREGADO, delivered.deliveryStatus());
    }
}
