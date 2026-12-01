package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.catalog.application.service.ProductPricingService;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.catalog.application.service.TaxCalculationResult;
import lat.nexofood.api.modules.catalog.application.service.TaxCalculationService;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.infrastructure.repository.CustomerAddressRepository;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.order.web.dto.request.OrderItemRequest;
import lat.nexofood.api.modules.order.web.dto.request.TableOrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.order.web.mapper.OrderItemMapper;
import lat.nexofood.api.modules.order.web.mapper.OrderMapper;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.store.application.service.customer.CurrentCustomerResolver;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantCustomerId;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantCustomerRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.service.guard.SubscriptionGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WaiterOrderFlowTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private TenantCustomerRepository tenantCustomerRepository;
    @Mock
    private TenantMemberRepository tenantMemberRepository;
    @Mock
    private CustomerAddressRepository customerAddressRepository;
    @Mock
    private ProductPricingService pricingService;
    @Mock
    private TaxCalculationService taxCalculationService;
    @Mock
    private CurrentCustomerResolver currentCustomerResolver;
    @Mock
    private SubscriptionGuard subscriptionGuard;
    @Mock
    private PaymentGuard paymentGuard;
    @Mock
    private TenantAccessService tenantAccessService;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private ProductStockService productStockService;
    @Mock
    private PaymentRepository paymentRepository;

    private OrderStateMachine stateMachine;
    private OrderServiceImpl orderService;

    @BeforeEach
    void setUp() {
        stateMachine = new OrderStateMachine();
        orderService = new OrderServiceImpl(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                new OrderMapper(new OrderItemMapper()),
                new OrderItemMapper(),
                currentCustomerResolver,
                subscriptionGuard,
                stateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                null,
                null,
                null,
                null,
                null,
                paymentRepository
        );
    }

    @Test
    @DisplayName("OrderStateMachine: MESERO solo puede pasar de LISTO_PARA_ENTREGA a ENTREGADO en DINE_IN o TAKEAWAY")
    void waiterStateTransitionsAreStrictlyLimited() {
        UUID actorId = UUID.randomUUID();

        Order dineInReady = Order.builder()
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryType(DeliveryType.DINE_IN)
                .build();
        assertDoesNotThrow(() ->
                stateMachine.validateTransition(dineInReady, OrderStatus.ENTREGADO, TenantStaffRole.MESERO, false, actorId)
        );

        Order takeawayReady = Order.builder()
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryType(DeliveryType.TAKEAWAY)
                .build();
        assertDoesNotThrow(() ->
                stateMachine.validateTransition(takeawayReady, OrderStatus.ENTREGADO, TenantStaffRole.MESERO, false, actorId)
        );

        Order deliveryReady = Order.builder()
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryType(DeliveryType.DELIVERY)
                .build();
        assertThrows(ForbiddenException.class, () ->
                stateMachine.validateTransition(deliveryReady, OrderStatus.EN_CAMINO, TenantStaffRole.MESERO, false, actorId)
        );

        Order pendingDineIn = Order.builder()
                .status(OrderStatus.PENDIENTE)
                .deliveryType(DeliveryType.DINE_IN)
                .build();
        assertThrows(ForbiddenException.class, () ->
                stateMachine.validateTransition(pendingDineIn, OrderStatus.EN_PREPARACION, TenantStaffRole.MESERO, false, actorId)
        );
        assertThrows(ForbiddenException.class, () ->
                stateMachine.validateTransition(pendingDineIn, OrderStatus.CANCELADO, TenantStaffRole.MESERO, false, actorId)
        );

        Order inPrepDineIn = Order.builder()
                .status(OrderStatus.EN_PREPARACION)
                .deliveryType(DeliveryType.DINE_IN)
                .build();
        assertThrows(ForbiddenException.class, () ->
                stateMachine.validateTransition(inPrepDineIn, OrderStatus.LISTO_PARA_ENTREGA, TenantStaffRole.MESERO, false, actorId)
        );
    }

    @Test
    @DisplayName("findByIdAndTenant: bloquea pedidos DELIVERY para MESERO y permite DINE_IN y TAKEAWAY")
    void waiterCannotReadDeliveryOrderById() {
        UUID tenantId = UUID.randomUUID();
        UUID deliveryOrderId = UUID.randomUUID();
        UUID dineInOrderId = UUID.randomUUID();
        Tenant tenant = Tenant.builder().id(tenantId).slug("demo").name("Demo").build();

        Order deliveryOrder = Order.builder()
                .id(deliveryOrderId)
                .tenant(tenant)
                .orderNumber("ORD-000010")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .build();
        Order dineInOrder = Order.builder()
                .id(dineInOrderId)
                .tenant(tenant)
                .orderNumber("ORD-000011")
                .deliveryType(DeliveryType.DINE_IN)
                .tableNumber("Mesa 3")
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .build();

        when(tenantAccessService.isSuperAdmin()).thenReturn(false);
        when(tenantAccessService.getCurrentUserRoleInTenant(tenantId)).thenReturn(Optional.of(TenantStaffRole.MESERO));
        when(orderRepository.findByIdAndTenantId(deliveryOrderId, tenantId)).thenReturn(Optional.of(deliveryOrder));
        when(orderRepository.findByIdAndTenantId(dineInOrderId, tenantId)).thenReturn(Optional.of(dineInOrder));

        assertThrows(ForbiddenException.class, () -> orderService.findByIdAndTenant(deliveryOrderId, tenantId));

        OrderResponse response = orderService.findByIdAndTenant(dineInOrderId, tenantId);
        assertEquals("Mesa 3", response.tableNumber());
        assertEquals(DeliveryType.DINE_IN, response.deliveryType());
    }

    @Test
    @DisplayName("createTableOrder: crea pedido DINE_IN con mesa, consume stock y registra pago interno APPROVED")
    void createTableOrderPersistsOrderAndApprovedInternalPayment() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .name("Restaurante Demo")
                .slug("restaurante-demo")
                .isActive(true)
                .isOpen(false)
                .dineInEnabled(false)
                .build();
        User waiterUser = User.builder().id(userId).email("mesero@demo.pe").fullName("Carlos Mesero").build();
        TenantCustomer customer = TenantCustomer.builder()
                .id(new TenantCustomerId(tenantId, userId))
                .tenant(tenant)
                .user(waiterUser)
                .isBlocked(false)
                .build();

        Product product = Product.builder()
                .id(productId)
                .tenant(tenant)
                .name("Ceviche Clásico")
                .stock(10)
                .isAvailable(true)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(currentCustomerResolver.resolveByTenantId(tenantId)).thenReturn(customer);
        when(productRepository.findByIdAndTenantId(productId, tenantId)).thenReturn(Optional.of(product));
        when(pricingService.calculateCurrentPrice(product)).thenReturn(new BigDecimal("35.00"));
        when(taxCalculationService.calculate(new BigDecimal("35.00"), null, 2)).thenReturn(
                TaxCalculationResult.builder()
                        .baseUnitPrice(new BigDecimal("35.00"))
                        .subtotal(new BigDecimal("70.00"))
                        .taxRate(BigDecimal.ZERO)
                        .taxAmount(BigDecimal.ZERO.setScale(2))
                        .tax(null)
                        .build()
        );
        when(orderRepository.countByTenantId(tenantId)).thenReturn(0L);
        when(orderRepository.existsByOrderNumberAndTenantId("ORD-000001", tenantId)).thenReturn(false);
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setId(UUID.randomUUID());
            return o;
        });

        TableOrderCreateRequest request = TableOrderCreateRequest.builder()
                .tableNumber("Mesa 7")
                .paymentMethod("YAPE_PLIN")
                .notes("Sin ají")
                .items(List.of(OrderItemRequest.builder().productId(productId).quantity(2).build()))
                .build();

        OrderResponse response = orderService.createTableOrder(tenantId, request);

        assertEquals(DeliveryType.DINE_IN, response.deliveryType());
        assertEquals(DeliveryStatus.NO_REPARTO, response.deliveryStatus());
        assertEquals("Mesa 7", response.tableNumber());
        assertEquals(OrderStatus.PENDIENTE, response.status());
        assertEquals(new BigDecimal("70.00"), response.total());

        verify(productStockService).consumeStock(eq(tenantId), any());

        ArgumentCaptor<Payment> paymentCaptor = ArgumentCaptor.forClass(Payment.class);
        verify(paymentRepository).save(paymentCaptor.capture());
        Payment savedPayment = paymentCaptor.getValue();
        assertEquals(PaymentStatus.APPROVED, savedPayment.getStatus());
        assertEquals("in_house_table_order", savedPayment.getStatusDetail());
        assertEquals("YAPE_PLIN", savedPayment.getPaymentMethod());
        assertNull(savedPayment.getMpOrderId());
        assertNotNull(savedPayment.getCheckoutSnapshot());
    }
}
