package lat.nexofood.api.modules.order.application.service;

import jakarta.persistence.criteria.Join;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lat.nexofood.api.common.audit.AuditAction;
import lat.nexofood.api.common.audit.SecurityAuditLogger;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.common.util.DeliveryFeeCalculator;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.catalog.application.service.ProductPricingService;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.catalog.application.service.ProductStockServiceImpl;
import lat.nexofood.api.modules.catalog.application.service.TaxCalculationResult;
import lat.nexofood.api.modules.catalog.application.service.TaxCalculationService;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.domain.ProductPrice;
import lat.nexofood.api.modules.catalog.domain.Tax;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.identity.domain.CustomerAddress;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.infrastructure.repository.CustomerAddressRepository;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.order.domain.BillingType;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderItem;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.order.web.dto.request.OrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.request.OrderItemRequest;
import lat.nexofood.api.modules.order.web.dto.request.TableOrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.order.web.mapper.OrderItemMapper;
import lat.nexofood.api.modules.order.web.mapper.OrderMapper;
import lat.nexofood.api.modules.payment.application.service.PaymentRefundService;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.application.service.customer.CurrentCustomerResolver;
import lat.nexofood.api.modules.store.application.service.delivery.DeliveryPricingService;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantCustomerId;
import lat.nexofood.api.modules.store.domain.TenantMember;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantCustomerRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.service.guard.SubscriptionGuard;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import lat.nexofood.api.modules.tracking.application.service.EtaEstimate;
import lat.nexofood.api.modules.tracking.application.service.EtaProvider;
import lat.nexofood.api.modules.billing.application.service.DocumentLookupService;
import lat.nexofood.api.modules.billing.application.service.ReceiptNumberService;
import lat.nexofood.api.modules.billing.web.dto.DniLookupResponse;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;
import lat.nexofood.api.modules.tracking.application.service.HaversineEtaProvider;
import org.locationtech.jts.geom.Point;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class OrderServiceImpl implements OrderService {

    private static final Set<String> ALLOWED_TABLE_PAYMENT_METHODS = Set.of(
            "EFECTIVO",
            "YAPE_PLIN",
            "TARJETA",
            "SALON"
    );

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final TenantRepository tenantRepository;
    private final TenantCustomerRepository tenantCustomerRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final CustomerAddressRepository customerAddressRepository;
    private final ProductPricingService pricingService;
    private final TaxCalculationService taxCalculationService;
    private final OrderMapper orderMapper;
    private final OrderItemMapper orderItemMapper;
    private final CurrentCustomerResolver currentCustomerResolver;
    private final SubscriptionGuard subscriptionGuard;
    private final OrderStateMachine orderStateMachine;
    private final PaymentGuard paymentGuard;
    private final TenantAccessService tenantAccessService;
    private final CurrentUserProvider currentUserProvider;
    private final ProductStockService productStockService;
    private final PaymentRefundService paymentRefundService;
    private final SecurityAuditLogger securityAuditLogger;
    private final EtaProvider etaProvider;

    @Autowired(required = false)
    private DeliveryFeeCalculator deliveryFeeCalculator = new DeliveryFeeCalculator();
    @Autowired(required = false)
    private DeliveryPricingService deliveryPricingService;
    @Autowired(required = false)
    private DocumentLookupService documentLookupService;
    @Autowired(required = false)
    private ReceiptNumberService receiptNumberService;
    private final DeliveryTrackingService deliveryTrackingService;
    private final NotificationService notificationService;
    private final PaymentRepository paymentRepository;
    @Autowired(required = false)
    private DeliveryDispatchService deliveryDispatchService;
    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Autowired
    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            @Autowired(required = false) ProductStockService productStockService,
            @Autowired(required = false) PaymentRefundService paymentRefundService,
            @Autowired(required = false) SecurityAuditLogger securityAuditLogger,
            @Autowired(required = false) EtaProvider etaProvider,
            @Autowired(required = false) DeliveryTrackingService deliveryTrackingService,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) PaymentRepository paymentRepository
    ) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.tenantRepository = tenantRepository;
        this.tenantCustomerRepository = tenantCustomerRepository;
        this.tenantMemberRepository = tenantMemberRepository;
        this.customerAddressRepository = customerAddressRepository;
        this.pricingService = pricingService;
        this.taxCalculationService = taxCalculationService;
        this.orderMapper = orderMapper;
        this.orderItemMapper = orderItemMapper;
        this.currentCustomerResolver = currentCustomerResolver;
        this.subscriptionGuard = subscriptionGuard;
        this.orderStateMachine = orderStateMachine != null ? orderStateMachine : new OrderStateMachine();
        this.paymentGuard = paymentGuard;
        this.tenantAccessService = tenantAccessService;
        this.currentUserProvider = currentUserProvider;
        this.productStockService = productStockService != null
                ? productStockService
                : (productRepository != null ? new ProductStockServiceImpl(productRepository) : null);
        this.paymentRefundService = paymentRefundService;
        this.securityAuditLogger = securityAuditLogger != null ? securityAuditLogger : new SecurityAuditLogger();
        this.etaProvider = etaProvider != null ? etaProvider : new HaversineEtaProvider();
        this.deliveryTrackingService = deliveryTrackingService;
        this.notificationService = notificationService;
        this.paymentRepository = paymentRepository;
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            ProductStockService productStockService,
            PaymentRefundService paymentRefundService,
            SecurityAuditLogger securityAuditLogger,
            EtaProvider etaProvider,
            DeliveryTrackingService deliveryTrackingService,
            NotificationService notificationService
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                paymentRefundService,
                securityAuditLogger,
                etaProvider,
                deliveryTrackingService,
                notificationService,
                null
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            ProductStockService productStockService,
            PaymentRefundService paymentRefundService,
            SecurityAuditLogger securityAuditLogger,
            EtaProvider etaProvider,
            DeliveryTrackingService deliveryTrackingService
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                paymentRefundService,
                securityAuditLogger,
                etaProvider,
                deliveryTrackingService,
                null
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            ProductStockService productStockService,
            PaymentRefundService paymentRefundService,
            SecurityAuditLogger securityAuditLogger
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                paymentRefundService,
                securityAuditLogger,
                null,
                null
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            ProductStockService productStockService,
            EtaProvider etaProvider,
            DeliveryTrackingService deliveryTrackingService
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                null,
                new SecurityAuditLogger(),
                etaProvider,
                deliveryTrackingService
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider,
            ProductStockService productStockService
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                productStockService,
                null,
                new SecurityAuditLogger(),
                null,
                null
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            TenantMemberRepository tenantMemberRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper,
            CurrentCustomerResolver currentCustomerResolver,
            SubscriptionGuard subscriptionGuard,
            OrderStateMachine orderStateMachine,
            PaymentGuard paymentGuard,
            TenantAccessService tenantAccessService,
            CurrentUserProvider currentUserProvider
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                tenantMemberRepository,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                currentCustomerResolver,
                subscriptionGuard,
                orderStateMachine,
                paymentGuard,
                tenantAccessService,
                currentUserProvider,
                null,
                null,
                new SecurityAuditLogger()
        );
    }

    public OrderServiceImpl(
            OrderRepository orderRepository,
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            TenantCustomerRepository tenantCustomerRepository,
            CustomerAddressRepository customerAddressRepository,
            ProductPricingService pricingService,
            TaxCalculationService taxCalculationService,
            OrderMapper orderMapper,
            OrderItemMapper orderItemMapper
    ) {
        this(
                orderRepository,
                productRepository,
                tenantRepository,
                tenantCustomerRepository,
                null,
                customerAddressRepository,
                pricingService,
                taxCalculationService,
                orderMapper,
                orderItemMapper,
                null,
                null,
                new OrderStateMachine(),
                null,
                null,
                null,
                null,
                null,
                new SecurityAuditLogger()
        );
    }

    @Override
    @Transactional
    public OrderResponse create(OrderCreateRequest request, UUID customerId) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new BadRequestException("La orden debe contener al menos un producto.");
        }

        UUID tenantId = request.tenantId();
        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant no encontrado con ID: " + tenantId));

        validateTenantActiveAndSubscribed(tenant);

        TenantCustomer customer = null;
        if (customerId != null) {
            customer = tenantCustomerRepository.findById(new TenantCustomerId(tenantId, customerId))
                    .orElse(null);
            if (customer != null && Boolean.TRUE.equals(customer.getIsBlocked())) {
                throw new ForbiddenException("Tu cuenta ha sido bloqueada por este comercio.");
            }
        } else if (currentCustomerResolver != null) {
            try {
                customer = currentCustomerResolver.resolveByTenantId(tenantId);
            } catch (ForbiddenException | BadRequestException e) {
                throw e;
            } catch (Exception ignored) {
                // En pruebas unitarias sin contexto de seguridad se permite customer nulo
            }
        }

        OrderDraft draft = buildDraftInternal(request, null, null, null, null, null, null, tenant, customer);
        Order savedOrder = persistFromDraft(draft, tenant, customer);
        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional
    public OrderResponse createTableOrder(UUID tenantId, TableOrderCreateRequest request) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new BadRequestException("La orden debe contener al menos un producto.");
        }
        if (request.tableNumber() == null || request.tableNumber().isBlank()) {
            throw new BadRequestException("El número o identificador de mesa es obligatorio.");
        }

        String normalizedTableNumber = request.tableNumber().trim();
        String resolvedPaymentMethod = resolveTablePaymentMethod(request.paymentMethod());

        Tenant tenant = tenantRepository.findById(tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Tenant no encontrado con ID: " + tenantId));

        if (Boolean.FALSE.equals(tenant.getIsActive())) {
            throw new BadRequestException("El restaurante '" + tenant.getName() + "' no se encuentra activo actualmente");
        }
        if (subscriptionGuard != null) {
            subscriptionGuard.assertActive(tenantId);
        }

        TenantCustomer customer = null;
        if (currentCustomerResolver != null) {
            try {
                customer = currentCustomerResolver.resolveByTenantId(tenantId);
            } catch (ForbiddenException | BadRequestException e) {
                throw e;
            } catch (Exception ignored) {
                // En pruebas unitarias sin contexto de seguridad se permite customer nulo
            }
        }

        OrderCreateRequest orderRequest = OrderCreateRequest.builder()
                .tenantId(tenantId)
                .deliveryType(DeliveryType.DINE_IN)
                .notes(request.notes())
                .items(request.items())
                .build();

        OrderDraft draft = buildDraftInternal(
                orderRequest,
                request.billingType(),
                request.dni(),
                request.customerBillingName(),
                request.ruc(),
                request.businessName(),
                request.fiscalAddress(),
                tenant,
                customer,
                normalizedTableNumber,
                true
        );

        Order savedOrder = persistFromDraft(draft, tenant, customer);

        if (paymentRepository != null) {
            UUID customerId = savedOrder.getCustomerId() != null
                    ? savedOrder.getCustomerId()
                    : resolveCustomerUserId(customer);
            Payment inHousePayment = Payment.builder()
                    .order(savedOrder)
                    .tenant(tenant)
                    .customerId(customerId)
                    .paymentMethod(resolvedPaymentMethod)
                    .status(PaymentStatus.APPROVED)
                    .statusDetail("in_house_table_order")
                    .amount(savedOrder.getTotal() != null ? savedOrder.getTotal() : draft.total())
                    .currency("PEN")
                    .checkoutSnapshot(draft)
                    .approvedAt(OffsetDateTime.now())
                    .stockReserved(false)
                    .build();
            paymentRepository.save(inHousePayment);
        }

        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional
    public OrderResponse createFromResolvedCustomer(
            OrderCreateRequest request,
            String ruc,
            TenantCustomer customer
    ) {
        OrderDraft draft = buildDraft(request, ruc, customer);
        Order savedOrder = persistFromDraft(draft, customer.getTenant(), customer);
        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDraft buildDraft(
            OrderCreateRequest request,
            String ruc,
            TenantCustomer customer
    ) {
        return buildDraft(request, null, null, ruc, customer);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDraft buildDraft(
            OrderCreateRequest request,
            BillingType billingType,
            String dni,
            String ruc,
            TenantCustomer customer
    ) {
        return buildDraft(request, billingType, dni, ruc, null, null, customer);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDraft buildDraft(
            OrderCreateRequest request,
            BillingType billingType,
            String dni,
            String ruc,
            String businessName,
            String fiscalAddress,
            TenantCustomer customer
    ) {
        return buildDraft(request, billingType, dni, null, ruc, businessName, fiscalAddress, customer);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderDraft buildDraft(
            OrderCreateRequest request,
            BillingType billingType,
            String dni,
            String customerBillingName,
            String ruc,
            String businessName,
            String fiscalAddress,
            TenantCustomer customer
    ) {
        if (request == null || request.items() == null || request.items().isEmpty()) {
            throw new BadRequestException("La orden debe contener al menos un producto.");
        }
        if (customer == null || customer.getTenant() == null) {
            throw new BadRequestException("El cliente y la tienda son obligatorios para crear el pedido.");
        }

        Tenant tenant = customer.getTenant();
        validateTenantActiveAndSubscribed(tenant);

        if (Boolean.TRUE.equals(customer.getIsBlocked())) {
            throw new ForbiddenException("Tu cuenta ha sido bloqueada por este comercio.");
        }

        return buildDraftInternal(request, billingType, dni, customerBillingName, ruc, businessName, fiscalAddress, tenant, customer);
    }

    private OrderDraft buildDraftInternal(
            OrderCreateRequest request,
            BillingType billingType,
            String dni,
            String customerBillingName,
            String ruc,
            String businessName,
            String fiscalAddress,
            Tenant tenant,
            TenantCustomer customer
    ) {
        return buildDraftInternal(
                request,
                billingType,
                dni,
                customerBillingName,
                ruc,
                businessName,
                fiscalAddress,
                tenant,
                customer,
                null,
                false
        );
    }

    private OrderDraft buildDraftInternal(
            OrderCreateRequest request,
            BillingType billingType,
            String dni,
            String customerBillingName,
            String ruc,
            String businessName,
            String fiscalAddress,
            Tenant tenant,
            TenantCustomer customer,
            String tableNumber,
            boolean skipChannelFlagCheck
    ) {
        UUID tenantId = tenant.getId();
        DeliveryType deliveryType = request.deliveryType() != null ? request.deliveryType() : DeliveryType.DELIVERY;

        if (!skipChannelFlagCheck) {
            if (deliveryType == DeliveryType.DELIVERY && Boolean.FALSE.equals(tenant.getDeliveryEnabled())) {
                throw new BadRequestException("El servicio de delivery no está habilitado para este restaurante.");
            }
            if (deliveryType == DeliveryType.TAKEAWAY && Boolean.FALSE.equals(tenant.getTakeawayEnabled())) {
                throw new BadRequestException("El retiro en tienda (Takeaway) no está habilitado para este restaurante.");
            }
            if (deliveryType == DeliveryType.DINE_IN && Boolean.FALSE.equals(tenant.getDineInEnabled())) {
                throw new BadRequestException("El consumo en local (Dine-in) no está habilitado para este restaurante.");
            }
        }

        UUID customerUserId = resolveCustomerUserId(customer);

        CustomerAddress address = null;
        String resolvedDeliveryAddress = request.deliveryAddress();
        Point resolvedDeliveryLocation = null;

        if (request.customerAddressId() != null) {
            if (customerUserId != null) {
                address = customerAddressRepository.findByIdAndUserId(request.customerAddressId(), customerUserId)
                        .orElseThrow(() -> new BadRequestException(
                                "La dirección seleccionada no existe o no pertenece a tu cuenta"
                        ));
            } else {
                address = customerAddressRepository.findById(request.customerAddressId())
                        .orElseThrow(() -> new BadRequestException("La dirección seleccionada no existe"));
            }
            if (resolvedDeliveryAddress == null || resolvedDeliveryAddress.isBlank()) {
                resolvedDeliveryAddress = address.getAddressLine();
            }
            resolvedDeliveryLocation = address.getLocation();
        }

        if (resolvedDeliveryLocation == null
                && request.deliveryLatitude() != null
                && request.deliveryLongitude() != null) {
            resolvedDeliveryLocation = GeoUtils.createPoint(
                    request.deliveryLatitude(),
                    request.deliveryLongitude()
            );
        }

        BigDecimal estimatedRouteDistanceKm = BigDecimal.ZERO;
        UUID resolvedAddressId = address != null ? address.getId() : null;
        Double resolvedLatitude = null;
        Double resolvedLongitude = null;

        if (deliveryType == DeliveryType.DELIVERY) {
            if (tenant.getLocation() != null && resolvedDeliveryLocation == null) {
                throw new BadRequestException(
                        "Para pedidos con entrega a domicilio (DELIVERY) debe indicar una dirección o ubicación de entrega"
                );
            }
            if (tenant.getLocation() != null
                    && resolvedDeliveryLocation != null
                    && tenant.getDeliveryRadiusKm() != null) {
                double distanceKm = GeoUtils.calculateDistanceKm(tenant.getLocation(), resolvedDeliveryLocation);
                if (BigDecimal.valueOf(distanceKm).compareTo(tenant.getDeliveryRadiusKm()) > 0) {
                    throw new BadRequestException(String.format(
                            "La dirección de entrega se encuentra fuera del área de cobertura del restaurante (%.2f km > %.2f km máx.)",
                            distanceKm,
                            tenant.getDeliveryRadiusKm()
                    ));
                }
            }
            if (tenant.getLocation() != null && resolvedDeliveryLocation != null) {
                EtaEstimate estimate = etaProvider.estimateFromStoreToCustomer(
                        tenant.getLocation(),
                        resolvedDeliveryLocation
                );
                if (estimate != null && estimate.estimatedRouteDistanceKm() != null) {
                    estimatedRouteDistanceKm = estimate.estimatedRouteDistanceKm();
                }
            }
            resolvedLatitude = GeoUtils.getLatitude(resolvedDeliveryLocation);
            resolvedLongitude = GeoUtils.getLongitude(resolvedDeliveryLocation);
        } else {
            // En TAKEAWAY o DINE_IN no se cobra envío
            resolvedDeliveryAddress = null;
            resolvedAddressId = null;
        }

        BigDecimal accumulatedSubtotal = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal accumulatedTaxTotal = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        List<OrderDraftItem> draftItems = new ArrayList<>();
        Map<UUID, Integer> requestedQuantitiesByProduct = new LinkedHashMap<>();
        LocalDateTime now = LocalDateTime.now();

        for (OrderItemRequest itemRequest : request.items()) {
            Product product = productRepository.findByIdAndTenantId(itemRequest.productId(), tenantId)
                    .orElseThrow(() -> new BadRequestException(
                            "El producto con ID " + itemRequest.productId() + " no existe o no pertenece a la tienda actual."
                    ));

            if (!Boolean.TRUE.equals(product.getIsAvailable())) {
                throw new BadRequestException("El producto '" + product.getName() + "' no está disponible actualmente.");
            }
            if (product.getCategory() != null && !Boolean.TRUE.equals(product.getCategory().getIsActive())) {
                throw new BadRequestException("El producto '" + product.getName() + "' pertenece a una categoría inactiva.");
            }

            int itemQty = itemRequest.quantity() != null ? itemRequest.quantity() : 0;
            int totalRequestedForProduct = requestedQuantitiesByProduct.merge(product.getId(), itemQty, Integer::sum);
            int availableStock = product.getStock() != null ? product.getStock() : 0;
            int effectiveAvailableStock = availableStock
                    + resolveReservedPendingQuantityBySameCustomer(tenantId, customerUserId, product.getId());
            if (totalRequestedForProduct <= 0 || effectiveAvailableStock < totalRequestedForProduct) {
                throw new BadRequestException(
                        "Stock insuficiente para el producto '" + product.getName() + "'. Disponible: "
                                + effectiveAvailableStock + ", solicitado: " + totalRequestedForProduct + "."
                );
            }

            BigDecimal sellingPrice = pricingService.calculateCurrentPrice(product);
            TaxCalculationResult calc = taxCalculationService.calculate(sellingPrice, product.getTax(), itemRequest.quantity());

            ProductPrice effectivePrice = pricingService.getEffectivePriceRule(product, now);
            if (effectivePrice == null) {
                effectivePrice = pricingService.getBasePriceRule(product);
            }
            Tax effectiveTax = calc != null ? calc.tax() : product.getTax();

            OrderDraftItem draftItem = OrderDraftItem.builder()
                    .productId(product.getId())
                    .productName(product.getName())
                    .priceId(effectivePrice != null ? effectivePrice.getId() : null)
                    .taxId(effectiveTax != null ? effectiveTax.getId() : null)
                    .unitPrice(calc != null ? calc.baseUnitPrice() : sellingPrice)
                    .unitCost(product.getCost() != null
                            ? product.getCost().setScale(2, RoundingMode.HALF_UP)
                            : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                    .quantity(itemRequest.quantity())
                    .lineSubtotal(calc != null ? calc.subtotal() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                    .taxRate(calc != null && calc.taxRate() != null ? calc.taxRate() : BigDecimal.ZERO)
                    .taxAmount(calc != null && calc.taxAmount() != null ? calc.taxAmount() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                    .notes(itemRequest.notes())
                    .build();

            draftItems.add(draftItem);
            accumulatedSubtotal = accumulatedSubtotal.add(draftItem.lineSubtotal());
            accumulatedTaxTotal = accumulatedTaxTotal.add(draftItem.taxAmount());
        }

        BigDecimal itemsTotal = accumulatedSubtotal.add(accumulatedTaxTotal).setScale(2, RoundingMode.HALF_UP);
        DeliveryPricingService pricing = deliveryPricingService != null
                ? deliveryPricingService
                : new DeliveryPricingService(deliveryFeeCalculator != null ? deliveryFeeCalculator : new DeliveryFeeCalculator());
        BigDecimal deliveryFee = pricing.quote(
                tenant,
                deliveryType,
                estimatedRouteDistanceKm,
                itemsTotal
        ).deliveryFee();

        BigDecimal total = itemsTotal.add(deliveryFee).setScale(2, RoundingMode.HALF_UP);

        String normalizedDni = dni != null && !dni.isBlank() ? dni.trim() : null;
        String normalizedRuc = ruc != null && !ruc.isBlank() ? ruc.trim() : null;
        String normalizedBillingName = customerBillingName != null && !customerBillingName.isBlank()
                ? customerBillingName.trim()
                : null;
        String normalizedBusinessName = businessName != null && !businessName.isBlank()
                ? businessName.trim()
                : null;
        String normalizedFiscalAddress = fiscalAddress != null && !fiscalAddress.isBlank()
                ? fiscalAddress.trim()
                : null;

        BillingType resolvedBillingType = resolveAndValidateBilling(tenant, billingType, normalizedDni, normalizedRuc);

        if (resolvedBillingType == BillingType.BOLETA) {
            normalizedBusinessName = null;
            normalizedFiscalAddress = null;
            if (documentLookupService != null && normalizedDni != null) {
                DniLookupResponse dniLookup = documentLookupService.lookupDni(normalizedDni);
                if (!dniLookup.unavailable() && dniLookup.fullName() != null && !dniLookup.fullName().isBlank()) {
                    normalizedBillingName = dniLookup.fullName();
                }
            }
        } else if (resolvedBillingType == BillingType.FACTURA) {
            normalizedBillingName = null;
            if (documentLookupService != null && normalizedRuc != null) {
                RucLookupResponse rucLookup = documentLookupService.lookupRuc(normalizedRuc);
                if (!rucLookup.unavailable()) {
                    if (!rucLookup.activeAndHabido()) {
                        throw new BadRequestException(
                                "El RUC " + normalizedRuc + " debe encontrarse ACTIVO y HABIDO en SUNAT.");
                    }
                    normalizedBusinessName = rucLookup.businessName();
                    if (rucLookup.fiscalAddress() != null && !rucLookup.fiscalAddress().isBlank()) {
                        normalizedFiscalAddress = rucLookup.fiscalAddress();
                    }
                }
            }
        } else {
            normalizedBillingName = null;
            normalizedBusinessName = null;
            normalizedFiscalAddress = null;
        }

        return OrderDraft.builder()
                .tenantId(tenantId)
                .customerUserId(customerUserId)
                .deliveryType(deliveryType)
                .tableNumber(tableNumber)
                .customerAddressId(resolvedAddressId)
                .deliveryAddress(resolvedDeliveryAddress)
                .deliveryLatitude(resolvedLatitude)
                .deliveryLongitude(resolvedLongitude)
                .billingType(resolvedBillingType)
                .dni(normalizedDni)
                .customerBillingName(normalizedBillingName)
                .ruc(normalizedRuc)
                .businessName(normalizedBusinessName)
                .fiscalAddress(normalizedFiscalAddress)
                .notes(request.notes())
                .subtotal(accumulatedSubtotal)
                .taxTotal(accumulatedTaxTotal)
                .deliveryFee(deliveryFee)
                .total(total)
                .items(draftItems)
                .build();
    }

    private BillingType resolveAndValidateBilling(Tenant tenant, BillingType billingType, String dni, String ruc) {
        boolean tenantBillingEnabled = tenant != null && tenant.isBillingEnabled();
        if (!tenantBillingEnabled) {
            if (billingType != null || dni != null || ruc != null) {
                throw new BadRequestException("Este comercio no tiene habilitada la emisión de boletas ni facturas (solo nota de pedido).");
            }
            return null;
        }
        if (billingType == BillingType.FACTURA && !tenant.allowsInvoice()) {
            throw new BadRequestException("Este comercio solo emite boletas de venta.");
        }
        if (billingType == BillingType.BOLETA) {
            if (ruc != null) {
                throw new BadRequestException("No debes enviar RUC cuando seleccionas BOLETA.");
            }
            if (dni == null || !dni.matches("^\\d{8}$")) {
                throw new BadRequestException("Para BOLETA debes ingresar un DNI válido de 8 dígitos.");
            }
            return BillingType.BOLETA;
        }
        if (billingType == BillingType.FACTURA) {
            if (dni != null) {
                throw new BadRequestException("No debes enviar DNI cuando seleccionas FACTURA.");
            }
            if (ruc == null || !ruc.matches("^(10|20)\\d{9}$")) {
                throw new BadRequestException("Para FACTURA debes ingresar un RUC válido de 11 dígitos que empiece con 10 o 20.");
            }
            return BillingType.FACTURA;
        }
        if (ruc != null) {
            if (!tenant.allowsInvoice()) {
                throw new BadRequestException("Este comercio solo emite boletas de venta.");
            }
            if (!ruc.matches("^(10|20)\\d{9}$")) {
                throw new BadRequestException("El RUC debe tener 11 dígitos y empezar con 10 o 20.");
            }
            return BillingType.FACTURA;
        }
        if (dni != null) {
            if (!dni.matches("^\\d{8}$")) {
                throw new BadRequestException("El DNI debe tener 8 dígitos.");
            }
            return BillingType.BOLETA;
        }
        return null;
    }

    @Override
    @Transactional
    public Order persistFromDraft(OrderDraft draft, Tenant tenant, TenantCustomer customer) {
        return persistFromDraft(draft, tenant, customer, false);
    }

    @Override
    @Transactional
    public Order persistFromDraft(
            OrderDraft draft,
            Tenant tenant,
            TenantCustomer customer,
            boolean skipStockConsumption
    ) {
        if (draft == null) {
            throw new BadRequestException("El borrador del pedido (draft) es obligatorio");
        }
        UUID tenantId = tenant.getId();

        CustomerAddress address = null;
        if (draft.customerAddressId() != null) {
            address = customerAddressRepository.findById(draft.customerAddressId()).orElse(null);
        }

        Point deliveryLocation = null;
        if (draft.deliveryType() == DeliveryType.DELIVERY) {
            if (draft.deliveryLatitude() != null && draft.deliveryLongitude() != null) {
                deliveryLocation = GeoUtils.createPoint(draft.deliveryLatitude(), draft.deliveryLongitude());
            } else if (address != null) {
                deliveryLocation = address.getLocation();
            }
        }

        String orderNumber = generateSequentialOrderNumber(tenantId);
        DeliveryType resolvedDeliveryType = draft.deliveryType() != null ? draft.deliveryType() : DeliveryType.DELIVERY;
        DeliveryStatus initialDeliveryStatus = resolvedDeliveryType == DeliveryType.DELIVERY
                ? DeliveryStatus.PENDIENTE_ASIGNACION
                : DeliveryStatus.NO_REPARTO;

        Order order = Order.builder()
                .tenant(tenant)
                .customer(customer)
                .customerId(draft.customerUserId())
                .address(address)
                .orderNumber(orderNumber)
                .billingType(draft.billingType())
                .dni(draft.dni())
                .customerBillingName(draft.customerBillingName())
                .ruc(draft.ruc())
                .businessName(draft.businessName())
                .fiscalAddress(draft.fiscalAddress())
                .deliveryType(resolvedDeliveryType)
                .tableNumber(draft.tableNumber())
                .status(OrderStatus.PENDIENTE)
                .deliveryStatus(initialDeliveryStatus)
                .deliveryAddress(draft.deliveryAddress())
                .deliveryLocation(deliveryLocation)
                .deliveryFee(draft.deliveryFee() != null ? draft.deliveryFee() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .subtotal(draft.subtotal() != null ? draft.subtotal() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .taxTotal(draft.taxTotal() != null ? draft.taxTotal() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .total(draft.total() != null ? draft.total() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP))
                .notes(draft.notes())
                .items(new ArrayList<>())
                .build();

        if (receiptNumberService != null && order.getBillingType() != null && tenant.isBillingEnabled()) {
            receiptNumberService.assignReceiptToOrder(order, tenant);
        }

        if (draft.items() != null && !draft.items().isEmpty()) {
            Map<UUID, Integer> quantitiesByProduct = new LinkedHashMap<>();
            for (OrderDraftItem draftItem : draft.items()) {
                if (draftItem.productId() != null && draftItem.quantity() != null && draftItem.quantity() > 0) {
                    quantitiesByProduct.merge(draftItem.productId(), draftItem.quantity(), Integer::sum);
                }
            }
            if (!skipStockConsumption) {
                consumeStockForDraft(tenantId, quantitiesByProduct);
            }

            for (OrderDraftItem draftItem : draft.items()) {
                Product product = draftItem.productId() != null
                        ? productRepository.findByIdAndTenantId(draftItem.productId(), tenantId).orElse(null)
                        : null;

                ProductPrice priceRule = null;
                if (product != null && product.getPrices() != null && draftItem.priceId() != null) {
                    priceRule = product.getPrices().stream()
                            .filter(pr -> draftItem.priceId().equals(pr.getId()))
                            .findFirst()
                            .orElse(null);
                }

                Tax tax = null;
                if (product != null && product.getTax() != null
                        && (draftItem.taxId() == null || draftItem.taxId().equals(product.getTax().getId()))) {
                    tax = product.getTax();
                }

                BigDecimal resolvedUnitCost = draftItem.unitCost();
                if (resolvedUnitCost == null && product != null && product.getCost() != null) {
                    resolvedUnitCost = product.getCost();
                }
                if (resolvedUnitCost == null) {
                    resolvedUnitCost = BigDecimal.ZERO;
                }

                OrderItem orderItem = OrderItem.builder()
                        .order(order)
                        .tenant(tenant)
                        .product(product)
                        .price(priceRule)
                        .tax(tax)
                        .productName(draftItem.productName())
                        .unitPrice(draftItem.unitPrice())
                        .unitCost(resolvedUnitCost.setScale(2, RoundingMode.HALF_UP))
                        .quantity(draftItem.quantity())
                        .subtotal(draftItem.lineSubtotal())
                        .taxRate(draftItem.taxRate() != null ? draftItem.taxRate() : BigDecimal.ZERO)
                        .taxAmount(draftItem.taxAmount() != null ? draftItem.taxAmount() : BigDecimal.ZERO)
                        .notes(draftItem.notes())
                        .build();

                order.getItems().add(orderItem);
            }
        }

        Order savedOrder = orderRepository.save(order);
        if (notificationService != null) {
            notificationService.notifyNewOrder(savedOrder != null ? savedOrder : order);
        }
        publishOrderEvent(savedOrder != null ? savedOrder : order, "ORDER_CREATED");
        if (!skipStockConsumption) {
            publishStockEvent(tenantId);
        }
        return savedOrder;
    }

    @Override
    @Transactional
    public Order createEntityFromApprovedPayment(Payment payment) {
        if (payment == null || payment.getCheckoutSnapshot() == null) {
            throw new BadRequestException("El pago aprobado no contiene un snapshot de checkout válido");
        }
        if (payment.getOrder() != null) {
            return payment.getOrder();
        }

        OrderDraft draft = payment.getCheckoutSnapshot();
        Tenant tenant = payment.getTenant() != null
                ? payment.getTenant()
                : tenantRepository.findById(draft.tenantId())
                        .orElseThrow(() -> new ResourceNotFoundException("Tenant no encontrado: " + draft.tenantId()));

        UUID customerUserId = draft.customerUserId() != null ? draft.customerUserId() : payment.getCustomerId();
        TenantCustomer customer = null;
        if (customerUserId != null && tenantCustomerRepository != null) {
            customer = tenantCustomerRepository.findById(new TenantCustomerId(tenant.getId(), customerUserId))
                    .orElse(null);
        }

        if (payment.getAmount() != null
                && draft.total() != null
                && payment.getAmount().compareTo(draft.total()) != 0) {
            throw new BadRequestException("El monto del pago no coincide con el total del snapshot del pedido");
        }

        boolean skipStockConsumption = Boolean.TRUE.equals(payment.getStockReserved());
        return persistFromDraft(draft, tenant, customer, skipStockConsumption);
    }

    @Override
    @Transactional
    public OrderResponse createFromApprovedPayment(Payment payment) {
        Order savedOrder = createEntityFromApprovedPayment(payment);
        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional
    public OrderResponse cancelByCustomer(String slug, UUID orderId, String reason) {
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = resolveCustomerUserId(customer);

        Order order = orderRepository.findByIdAndTenantIdAndCustomerUserIdForUpdate(orderId, tenantId, userId)
                .or(() -> orderRepository.findByIdAndTenantIdAndCustomerUserId(orderId, tenantId, userId))
                .orElseThrow(() -> new ResourceNotFoundException("Pedido no encontrado en tu historial"));

        if (order.getStatus() != OrderStatus.PENDIENTE) {
            throw new ResourceConflictException(
                    "Solo puedes cancelar el pedido y recibir el reembolso mientras se encuentre en estado PENDIENTE (estado actual: "
                            + order.getStatus() + ")"
            );
        }

        String resolvedReason = (reason != null && !reason.isBlank())
                ? reason.trim()
                : "Cancelado por el cliente en estado PENDIENTE";

        if (paymentRefundService != null) {
            paymentRefundService.refundOrderPayment(order, resolvedReason);
        }

        restoreStockForOrder(order);
        order.setStatus(OrderStatus.CANCELADO);
        order.setEstimatedDeliveryMinutes(null);
        order.setEstimatedArrivalAt(null);
        Order savedOrder = orderRepository.save(order);

        if (notificationService != null) {
            notificationService.notifyOrderStatusChanged(savedOrder != null ? savedOrder : order);
        }
        publishOrderEvent(savedOrder != null ? savedOrder : order, "ORDER_CANCELED");
        publishStockEvent(tenantId);

        securityAuditLogger.logEvent(
                AuditAction.ORDER_CANCELLATION,
                tenantId,
                orderId.toString(),
                "Pedido " + order.getOrderNumber() + " cancelado por el cliente en estado PENDIENTE (" + resolvedReason + ")"
        );

        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponse findByIdAndTenant(UUID orderId, UUID tenantId) {
        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));
        if (isWaiterOnly(tenantId) && order.getDeliveryType() == DeliveryType.DELIVERY) {
            throw new ForbiddenException("El rol MESERO solo puede consultar pedidos en salón (DINE_IN) o para llevar (TAKEAWAY)");
        }
        return orderMapper.toResponse(order);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> findAllByTenant(UUID tenantId) {
        return orderRepository.findAllByTenantId(tenantId)
                .stream()
                .map(orderMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<OrderResponse> findByTenantPaginated(
            UUID tenantId,
            OrderStatus status,
            DeliveryType deliveryType,
            OffsetDateTime fromDate,
            OffsetDateTime toDate,
            OffsetDateTime deliveredFrom,
            String search,
            Pageable pageable
    ) {
        int safeSize = Math.min(Math.max(pageable.getPageSize(), 1), 100);
        Pageable safePageable = safeSize == pageable.getPageSize()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), safeSize, pageable.getSort());
        boolean waiterOnly = isWaiterOnly(tenantId);

        Specification<Order> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenant").get("id"), tenantId));
            if (waiterOnly) {
                predicates.add(root.get("deliveryType").in(DeliveryType.DINE_IN, DeliveryType.TAKEAWAY));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }
            if (deliveryType != null) {
                predicates.add(cb.equal(root.get("deliveryType"), deliveryType));
            }
            if (fromDate != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromDate));
            }
            if (toDate != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("createdAt"), toDate));
            }
            if (deliveredFrom != null) {
                predicates.add(
                        cb.or(
                                cb.notEqual(root.get("status"), OrderStatus.ENTREGADO),
                                cb.greaterThanOrEqualTo(root.get("updatedAt"), deliveredFrom)
                        )
                );
            }
            if (search != null && !search.isBlank()) {
                String pattern = "%" + search.trim().toLowerCase() + "%";
                Join<Order, TenantCustomer> customerJoin = root.join("customer", JoinType.LEFT);
                Join<TenantCustomer, User> userJoin = customerJoin.join("user", JoinType.LEFT);
                predicates.add(
                        cb.or(
                                cb.like(cb.lower(root.get("orderNumber")), pattern),
                                cb.like(cb.lower(cb.coalesce(root.get("tableNumber"), "")), pattern),
                                cb.like(cb.lower(userJoin.get("fullName")), pattern),
                                cb.like(cb.lower(userJoin.get("email")), pattern)
                        )
                );
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Page<Order> page = orderRepository.findAll(spec, safePageable);
        return PageResponse.from(page.map(orderMapper::toResponse));
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getKitchenOrders(UUID tenantId) {
        return orderRepository.findAllByTenantIdAndStatusOrderByCreatedAtAsc(tenantId, OrderStatus.EN_PREPARACION)
                .stream()
                .map(orderMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderResponse> getMyAssignedDeliveries(UUID tenantId, OrderStatus status) {
        if (currentUserProvider == null) {
            throw new BadRequestException("No se pudo identificar al repartidor autenticado");
        }
        UUID staffUserId = currentUserProvider.getCurrentUserId();
        List<Order> orders;
        if (status != null) {
            orders = orderRepository.findAllByTenantIdAndDeliveryStaffIdAndStatusOrderByCreatedAtAsc(
                    tenantId, staffUserId, status
            );
        } else {
            orders = orderRepository.findAllByTenantIdAndDeliveryStaffIdOrderByCreatedAtAsc(
                    tenantId, staffUserId
            );
        }
        return orders.stream()
                .map(orderMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public PageResponse<OrderResponse> getMyOrdersBySlug(String slug, Pageable pageable) {
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = resolveCustomerUserId(customer);

        Page<Order> page = orderRepository.findAllByTenantIdAndCustomerUserIdOrderByCreatedAtDesc(
                tenantId, userId, pageable
        );
        return PageResponse.from(page.map(orderMapper::toResponse));
    }

    @Override
    @Transactional
    public OrderResponse getMyOrderDetailBySlug(String slug, UUID orderId) {
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = resolveCustomerUserId(customer);

        Order order = orderRepository.findByIdAndTenantIdAndCustomerUserId(orderId, tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido no encontrado en tu historial"));

        return orderMapper.toResponse(order);
    }

    @Override
    @Transactional
    public OrderResponse updateStatus(UUID tenantId, UUID orderId, OrderStatus newStatus) {
        Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                .or(() -> orderRepository.findByIdAndTenantId(orderId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        boolean isSuperAdmin = tenantAccessService != null && tenantAccessService.isSuperAdmin();
        TenantStaffRole staffRole = null;
        UUID actorUserId = null;

        if (currentUserProvider != null) {
            try {
                actorUserId = currentUserProvider.getCurrentUserId();
            } catch (Exception ignored) {
            }
        }
        if (tenantAccessService != null && !isSuperAdmin) {
            staffRole = tenantAccessService.getCurrentUserRoleInTenant(tenantId).orElse(null);
        } else if (tenantAccessService == null) {
            isSuperAdmin = true;
        }

        OrderStatus previousStatus = order.getStatus();
        orderStateMachine.validateTransition(order, newStatus, staffRole, isSuperAdmin, actorUserId);

        if (newStatus == OrderStatus.EN_CAMINO
                && order.getDeliveryType() == DeliveryType.DELIVERY
                && order.getDeliveryStaff() == null) {
            throw new BadRequestException("No se puede pasar a estado 'En camino' sin haber asignado un repartidor.");
        }

        if (newStatus == OrderStatus.EN_PREPARACION && paymentGuard != null) {
            paymentGuard.assertCanMoveToPreparation(order);
        }

        if (newStatus == OrderStatus.CANCELADO && paymentRefundService != null) {
            paymentRefundService.refundOrderPayment(order, "Pedido cancelado desde el restaurante (" + previousStatus + ")");
        }

        if (newStatus == OrderStatus.CANCELADO && previousStatus != OrderStatus.CANCELADO) {
            restoreStockForOrder(order);
        }

        order.setStatus(newStatus);
        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            order.setDeliveryStatus(DeliveryStatus.NO_REPARTO);
        } else if (newStatus == OrderStatus.LISTO_PARA_ENTREGA) {
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
        } else if (newStatus == OrderStatus.EN_CAMINO) {
            order.setDeliveryStatus(DeliveryStatus.EN_CAMINO);
        } else if (newStatus == OrderStatus.ENTREGADO) {
            order.setDeliveryStatus(DeliveryStatus.ENTREGADO);
        }
        OffsetDateTime now = OffsetDateTime.now();

        if (newStatus == OrderStatus.EN_CAMINO) {
            order.setDispatchedAt(now);
            applyStoreToCustomerEtaIfPossible(order);
        } else if (newStatus == OrderStatus.ENTREGADO) {
            order.setDeliveredAt(now);
            order.setEstimatedDeliveryMinutes(0);
        } else if (newStatus == OrderStatus.CANCELADO) {
            order.setEstimatedDeliveryMinutes(null);
            order.setEstimatedArrivalAt(null);
        }

        Order savedOrder = orderRepository.save(order);

        if (newStatus == OrderStatus.LISTO_PARA_ENTREGA
                && savedOrder != null
                && savedOrder.getDeliveryType() == DeliveryType.DELIVERY
                && deliveryDispatchService != null) {
            deliveryDispatchService.onOrderReadyForDelivery(savedOrder);
            savedOrder = orderRepository.findByIdAndTenantId(savedOrder.getId(), tenantId).orElse(savedOrder);
        } else if (newStatus == OrderStatus.CANCELADO
                && savedOrder != null
                && deliveryDispatchService != null) {
            deliveryDispatchService.cancelPendingOffersForOrder(savedOrder.getId());
        }

        if (newStatus == OrderStatus.EN_CAMINO && deliveryTrackingService != null) {
            deliveryTrackingService.onOrderDispatched(savedOrder);
        } else if ((newStatus == OrderStatus.ENTREGADO || newStatus == OrderStatus.CANCELADO)
                && deliveryTrackingService != null) {
            deliveryTrackingService.onOrderClosed(savedOrder);
        } else if (deliveryTrackingService != null) {
            deliveryTrackingService.broadcastOrderState(savedOrder);
        }

        if (newStatus == OrderStatus.CANCELADO) {
            securityAuditLogger.logEvent(
                    AuditAction.ORDER_CANCELLATION,
                    tenantId,
                    orderId.toString(),
                    "Pedido " + order.getOrderNumber() + " cancelado desde estado " + previousStatus
            );
        }

        if (newStatus == OrderStatus.ENTREGADO) {
            awardLoyaltyPoints(savedOrder);
        }

        if (notificationService != null) {
            notificationService.notifyOrderStatusChanged(savedOrder != null ? savedOrder : order);
        }
        publishOrderEvent(savedOrder != null ? savedOrder : order, "ORDER_STATUS_CHANGED");
        if (newStatus == OrderStatus.CANCELADO) {
            publishStockEvent(tenantId);
        }

        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional
    public OrderResponse releasePendingOrder(UUID tenantId, UUID orderId) {
        Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                .or(() -> orderRepository.findByIdAndTenantId(orderId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getStatus() != OrderStatus.PENDIENTE) {
            throw new BadRequestException("Solo se pueden liberar órdenes en estado PENDIENTE. Estado actual: " + order.getStatus());
        }
        if (hasApprovedPayment(order)) {
            throw new BadRequestException("La orden ya cuenta con un pago aprobado; cancélela mediante actualización de estado para procesar el reembolso.");
        }

        restoreStockForOrder(order);
        order.setStatus(OrderStatus.CANCELADO);
        order.setEstimatedDeliveryMinutes(null);
        order.setEstimatedArrivalAt(null);

        Order savedOrder = orderRepository.save(order);
        if (deliveryTrackingService != null) {
            deliveryTrackingService.onOrderClosed(savedOrder);
        }
        securityAuditLogger.logEvent(
                AuditAction.ORDER_CANCELLATION,
                tenantId,
                orderId.toString(),
                "Pedido " + order.getOrderNumber() + " liberado manualmente desde PENDIENTE"
        );
        if (notificationService != null) {
            notificationService.notifyOrderStatusChanged(savedOrder != null ? savedOrder : order);
        }
        publishOrderEvent(savedOrder != null ? savedOrder : order, "ORDER_RELEASED");
        publishStockEvent(tenantId);
        return orderMapper.toResponse(savedOrder);
    }

    @Override
    @Transactional
    public int releaseExpiredPendingOrdersForTenant(UUID tenantId, OffsetDateTime cutoff) {
        List<Order> expiredOrders = orderRepository.findExpiredUnpaidPendingOrders(
                tenantId,
                OrderStatus.PENDIENTE,
                lat.nexofood.api.modules.payment.domain.PaymentStatus.APPROVED,
                cutoff
        );
        int released = 0;
        for (Order candidate : expiredOrders) {
            Order locked = orderRepository.findByIdAndTenantIdForUpdate(candidate.getId(), tenantId).orElse(candidate);
            if (locked.getStatus() != OrderStatus.PENDIENTE) {
                continue;
            }
            if (hasApprovedPayment(locked)) {
                continue;
            }
            restoreStockForOrder(locked);
            locked.setStatus(OrderStatus.CANCELADO);
            locked.setEstimatedDeliveryMinutes(null);
            locked.setEstimatedArrivalAt(null);
            Order saved = orderRepository.save(locked);
            if (deliveryTrackingService != null) {
                deliveryTrackingService.onOrderClosed(saved);
            }
            securityAuditLogger.logEvent(
                    AuditAction.ORDER_CANCELLATION,
                    tenantId,
                    locked.getId().toString(),
                    "Pedido " + locked.getOrderNumber() + " liberado automáticamente por expiración de tiempo pendiente"
            );
            if (notificationService != null) {
                notificationService.notifyOrderStatusChanged(saved != null ? saved : locked);
            }
            publishOrderEvent(saved != null ? saved : locked, "ORDER_EXPIRED_RELEASED");
            publishStockEvent(tenantId);
            released++;
        }
        return released;
    }

    @Override
    @Transactional
    public void cancelPendingOrderFromRefund(Order order) {
        if (order == null || order.getStatus() != OrderStatus.PENDIENTE) {
            return;
        }
        restoreStockForOrder(order);
        order.setStatus(OrderStatus.CANCELADO);
        order.setEstimatedDeliveryMinutes(null);
        order.setEstimatedArrivalAt(null);
        Order savedOrder = orderRepository.save(order);
        if (deliveryTrackingService != null) {
            deliveryTrackingService.onOrderClosed(savedOrder != null ? savedOrder : order);
        }
        publishOrderEvent(savedOrder != null ? savedOrder : order, "ORDER_CANCELED");
        if (order.getTenant() != null) {
            publishStockEvent(order.getTenant().getId());
        }
    }

    @Override
    @Transactional
    public OrderResponse assignDeliveryStaff(UUID tenantId, UUID orderId, UUID deliveryStaffUserId) {
        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("Solo se puede asignar repartidor a pedidos con modalidad DELIVERY");
        }
        if (order.getStatus() == OrderStatus.ENTREGADO || order.getStatus() == OrderStatus.CANCELADO) {
            throw new BadRequestException("No se puede asignar repartidor a un pedido finalizado o cancelado");
        }

        TenantMember staffMember = tenantMemberRepository
                .findByTenantIdAndUserIdAndIsActiveTrue(tenantId, deliveryStaffUserId)
                .orElseThrow(() -> new BadRequestException(
                        "El usuario indicado no es un miembro activo de este restaurante"
                ));

        if (staffMember.getRole() != TenantStaffRole.REPARTIDOR) {
            throw new BadRequestException("El miembro seleccionado no tiene el rol de REPARTIDOR en este restaurante");
        }

        order.setDeliveryStaff(staffMember.getUser());
        if (order.getStatus() == OrderStatus.LISTO_PARA_ENTREGA
                && (order.getDeliveryStatus() == null || order.getDeliveryStatus() == DeliveryStatus.PENDIENTE_ASIGNACION)) {
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
        }
        applyStoreToCustomerEtaIfPossible(order);

        Order saved = orderRepository.save(order);
        if (deliveryDispatchService != null) {
            deliveryDispatchService.cancelPendingOffersForOrder(saved.getId());
        }
        if (saved.getStatus() == OrderStatus.EN_CAMINO && deliveryTrackingService != null) {
            deliveryTrackingService.onOrderDispatched(saved);
        } else if (deliveryTrackingService != null) {
            deliveryTrackingService.broadcastOrderState(saved);
        }
        publishOrderEvent(saved, "DRIVER_ASSIGNED");
        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.DISPATCH, "DRIVER_ASSIGNED", saved.getId(), null);
        }
        return orderMapper.toResponse(saved);
    }

    private boolean hasApprovedPayment(Order order) {
        if (paymentGuard == null || order == null || order.getId() == null) {
            return false;
        }
        try {
            paymentGuard.assertCanMoveToPreparation(order);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private UUID resolveCustomerUserId(TenantCustomer customer) {
        if (customer == null) {
            return null;
        }
        if (customer.getUser() != null && customer.getUser().getId() != null) {
            return customer.getUser().getId();
        }
        if (customer.getId() != null) {
            return customer.getId().getUserId();
        }
        return null;
    }

    private void applyStoreToCustomerEtaIfPossible(Order order) {
        if (order == null || etaProvider == null) {
            return;
        }
        Tenant tenant = order.getTenant();
        if (tenant != null && tenant.getLocation() != null && order.getDeliveryLocation() != null) {
            EtaEstimate estimate = etaProvider.estimateFromStoreToCustomer(
                    tenant.getLocation(),
                    order.getDeliveryLocation()
            );
            order.setEstimatedDistanceKm(estimate.estimatedRouteDistanceKm());
            order.setEstimatedDeliveryMinutes(estimate.estimatedMinutes());
            order.setEstimatedArrivalAt(estimate.estimatedArrivalAt());
        }
    }

    private void awardLoyaltyPoints(Order order) {
        TenantCustomer customer = order.getCustomer();
        if (customer == null) {
            return;
        }
        BigDecimal orderTotal = order.getTotal() != null ? order.getTotal() : BigDecimal.ZERO;
        int earnedPoints = Math.max(1, orderTotal.setScale(0, RoundingMode.DOWN).intValue());
        int currentPoints = customer.getLoyaltyPoints() != null ? customer.getLoyaltyPoints() : 0;
        customer.setLoyaltyPoints(currentPoints + earnedPoints);

        int currentTotalOrders = customer.getTotalOrders() != null ? customer.getTotalOrders() : 0;
        customer.setTotalOrders(currentTotalOrders + 1);
        OffsetDateTime now = OffsetDateTime.now();
        if (customer.getFirstOrderAt() == null) {
            customer.setFirstOrderAt(now);
        }
        customer.setLastOrderAt(now);

        if (tenantCustomerRepository != null) {
            tenantCustomerRepository.save(customer);
        }
    }

    private void validateTenantActiveAndSubscribed(Tenant tenant) {
        if (Boolean.FALSE.equals(tenant.getIsActive())) {
            throw new BadRequestException("El restaurante '" + tenant.getName() + "' no se encuentra activo actualmente");
        }
        if (Boolean.FALSE.equals(tenant.getIsOpen())) {
            throw new BadRequestException("El restaurante '" + tenant.getName() + "' se encuentra cerrado en este momento");
        }
        if (subscriptionGuard != null) {
            subscriptionGuard.assertActive(tenant.getId());
        }
    }

    private int resolveReservedPendingQuantityBySameCustomer(
            UUID tenantId,
            UUID customerUserId,
            UUID productId
    ) {
        if (paymentRepository == null || tenantId == null || customerUserId == null || productId == null) {
            return 0;
        }
        List<Payment> pendingPayments = paymentRepository.findAllByTenantIdAndCustomerIdAndStatusIn(
                tenantId,
                customerUserId,
                List.of(PaymentStatus.PENDING)
        );
        if (pendingPayments == null || pendingPayments.isEmpty()) {
            return 0;
        }
        int reserved = 0;
        for (Payment pending : pendingPayments) {
            if (!Boolean.TRUE.equals(pending.getStockReserved())
                    || pending.getOrder() != null
                    || pending.getCheckoutSnapshot() == null
                    || pending.getCheckoutSnapshot().items() == null) {
                continue;
            }
            for (OrderDraftItem item : pending.getCheckoutSnapshot().items()) {
                if (item != null && productId.equals(item.productId()) && item.quantity() != null && item.quantity() > 0) {
                    reserved += item.quantity();
                }
            }
        }
        return reserved;
    }

    private void consumeStockForDraft(UUID tenantId, Map<UUID, Integer> quantitiesByProduct) {
        if (productStockService == null || quantitiesByProduct == null || quantitiesByProduct.isEmpty()) {
            return;
        }
        productStockService.consumeStock(tenantId, quantitiesByProduct);
    }

    private void restoreStockForOrder(Order order) {
        if (productStockService == null || order == null || order.getTenant() == null
                || order.getItems() == null || order.getItems().isEmpty()) {
            return;
        }
        Map<UUID, Integer> quantitiesByProduct = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            if (item.getProduct() != null && item.getProduct().getId() != null
                    && item.getQuantity() != null && item.getQuantity() > 0) {
                quantitiesByProduct.merge(item.getProduct().getId(), item.getQuantity(), Integer::sum);
            }
        }
        if (!quantitiesByProduct.isEmpty()) {
            productStockService.restoreStock(order.getTenant().getId(), quantitiesByProduct);
        }
    }

    private boolean isWaiterOnly(UUID tenantId) {
        if (tenantAccessService == null || tenantId == null) {
            return false;
        }
        try {
            if (tenantAccessService.isSuperAdmin()) {
                return false;
            }
            return tenantAccessService.getCurrentUserRoleInTenant(tenantId)
                    .map(role -> role == TenantStaffRole.MESERO)
                    .orElse(false);
        } catch (Exception ignored) {
            return false;
        }
    }

    private String resolveTablePaymentMethod(String paymentMethod) {
        if (paymentMethod == null || paymentMethod.isBlank()) {
            return "EFECTIVO";
        }
        String normalized = paymentMethod.trim().toUpperCase();
        if (!ALLOWED_TABLE_PAYMENT_METHODS.contains(normalized)) {
            throw new BadRequestException(
                    "Método de pago no válido para pedido en mesa. Valores permitidos: EFECTIVO, YAPE_PLIN, TARJETA, SALON"
            );
        }
        return normalized;
    }

    private void publishOrderEvent(Order order, String action) {
        if (realtimeEventPublisher == null || order == null || order.getTenant() == null) {
            return;
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (order.getDeliveryType() != null) {
            metadata.put("deliveryType", order.getDeliveryType().name());
        }
        if (order.getStatus() != null) {
            metadata.put("status", order.getStatus().name());
        }
        if (order.getTableNumber() != null && !order.getTableNumber().isBlank()) {
            metadata.put("tableNumber", order.getTableNumber());
        }
        realtimeEventPublisher.publish(order.getTenant().getId(), RealtimeTopic.ORDERS, action, order.getId(), metadata);
    }

    private void publishStockEvent(UUID tenantId) {
        if (realtimeEventPublisher != null && tenantId != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.INVENTORY, "STOCK_UPDATED");
        }
    }

    private String generateSequentialOrderNumber(UUID tenantId) {
        long count = orderRepository.countByTenantId(tenantId);
        long nextSeq = count + 1;
        String candidate = String.format("ORD-%06d", nextSeq);
        while (orderRepository.existsByOrderNumberAndTenantId(candidate, tenantId)) {
            nextSeq++;
            candidate = String.format("ORD-%06d", nextSeq);
        }
        return candidate;
    }
}
