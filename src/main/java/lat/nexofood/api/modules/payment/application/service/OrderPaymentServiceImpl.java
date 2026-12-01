package lat.nexofood.api.modules.payment.application.service;

import lat.nexofood.api.common.config.TenantConnectionPreparer;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.PaymentGatewayException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.TenantContext;
import lat.nexofood.api.modules.cart.domain.Cart;
import lat.nexofood.api.modules.cart.infrastructure.repository.CartItemRepository;
import lat.nexofood.api.modules.cart.infrastructure.repository.CartRepository;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.order.application.service.OrderService;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.payment.domain.MpOrderStatusMapper;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.FrontendProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderRequest;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderRequest.MpConfig;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderRequest.MpItem;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderRequest.MpOnlineConfig;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderRequest.MpPayer;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpOrderResponse;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.payment.web.dto.response.CheckoutPaymentResponse;
import lat.nexofood.api.modules.payment.web.dto.response.PaymentResponse;
import lat.nexofood.api.modules.payment.web.dto.response.PaymentStatusResponse;
import lat.nexofood.api.modules.payment.web.mapper.PaymentMapper;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.application.service.customer.CurrentCustomerResolver;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
public class OrderPaymentServiceImpl implements OrderPaymentService {

    private final PaymentRepository paymentRepository;
    private final OrderService orderService;
    private final OrderRepository orderRepository;
    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final MercadoPagoClient mercadoPagoClient;
    private final MercadoPagoOAuthService oauthService;
    private final PaymentRefundService paymentRefundService;
    private final MercadoPagoProperties properties;
    private final FrontendProperties frontendProperties;
    private final CurrentCustomerResolver currentCustomerResolver;
    private final PaymentMapper paymentMapper;
    private final TenantConnectionPreparer tenantConnectionPreparer;
    private final ProductStockService productStockService;

    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Autowired
    public OrderPaymentServiceImpl(
            PaymentRepository paymentRepository,
            OrderService orderService,
            OrderRepository orderRepository,
            CartRepository cartRepository,
            CartItemRepository cartItemRepository,
            MercadoPagoClient mercadoPagoClient,
            MercadoPagoOAuthService oauthService,
            PaymentRefundService paymentRefundService,
            MercadoPagoProperties properties,
            FrontendProperties frontendProperties,
            CurrentCustomerResolver currentCustomerResolver,
            PaymentMapper paymentMapper,
            @Autowired(required = false) TenantConnectionPreparer tenantConnectionPreparer,
            @Autowired(required = false) ProductStockService productStockService
    ) {
        this.paymentRepository = paymentRepository;
        this.orderService = orderService;
        this.orderRepository = orderRepository;
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
        this.mercadoPagoClient = mercadoPagoClient;
        this.oauthService = oauthService;
        this.paymentRefundService = paymentRefundService;
        this.properties = properties;
        this.frontendProperties = frontendProperties;
        this.currentCustomerResolver = currentCustomerResolver;
        this.paymentMapper = paymentMapper;
        this.tenantConnectionPreparer = tenantConnectionPreparer;
        this.productStockService = productStockService;
    }

    public OrderPaymentServiceImpl(
            PaymentRepository paymentRepository,
            OrderService orderService,
            OrderRepository orderRepository,
            CartRepository cartRepository,
            CartItemRepository cartItemRepository,
            MercadoPagoClient mercadoPagoClient,
            MercadoPagoOAuthService oauthService,
            PaymentRefundService paymentRefundService,
            MercadoPagoProperties properties,
            FrontendProperties frontendProperties,
            CurrentCustomerResolver currentCustomerResolver,
            PaymentMapper paymentMapper,
            TenantConnectionPreparer tenantConnectionPreparer
    ) {
        this(
                paymentRepository,
                orderService,
                orderRepository,
                cartRepository,
                cartItemRepository,
                mercadoPagoClient,
                oauthService,
                paymentRefundService,
                properties,
                frontendProperties,
                currentCustomerResolver,
                paymentMapper,
                tenantConnectionPreparer,
                null
        );
    }

    @Override
    @Transactional
    public CheckoutPaymentResponse startCheckout(OrderDraft draft, TenantCustomer customer) {
        if (draft == null || customer == null || customer.getTenant() == null) {
            throw new BadRequestException("Los datos del pedido y del cliente son obligatorios para iniciar el pago");
        }

        Tenant tenant = customer.getTenant();
        String accessToken = oauthService.getValidAccessToken(tenant);

        UUID customerUserId = draft.customerUserId() != null
                ? draft.customerUserId()
                : (customer.getUser() != null ? customer.getUser().getId() : customer.getId().getUserId());

        // Cancelar intentos PENDING previos del mismo cliente en la tienda y restaurar stock reservado
        cancelPreviousPendingAttempts(tenant, customerUserId, accessToken);

        // Reservar atómicamente el stock de todos los productos del draft al iniciar el checkout
        Map<UUID, Integer> quantitiesToReserve = extractQuantitiesFromDraft(draft);
        boolean reservedStock = false;
        if (productStockService != null && !quantitiesToReserve.isEmpty()) {
            productStockService.consumeStock(tenant.getId(), quantitiesToReserve);
            reservedStock = true;
        }

        Duration expirationDuration = parseOrderExpirationDuration();
        OffsetDateTime expiresAt = OffsetDateTime.now().plus(expirationDuration);
        String currency = properties.getCurrency() != null && !properties.getCurrency().isBlank()
                ? properties.getCurrency()
                : "PEN";

        Payment payment = Payment.builder()
                .tenant(tenant)
                .customerId(customerUserId)
                .status(PaymentStatus.PENDING)
                .amount(draft.total().setScale(2, RoundingMode.HALF_UP))
                .currency(currency)
                .checkoutSnapshot(draft)
                .expiresAt(expiresAt)
                .stockReserved(reservedStock)
                .build();

        Payment savedPayment = paymentRepository.save(payment);

        String customerEmail = (properties.getTestPayerEmail() != null && !properties.getTestPayerEmail().isBlank())
                ? properties.getTestPayerEmail().trim()
                : (customer.getUser() != null && customer.getUser().getEmail() != null
                ? customer.getUser().getEmail()
                : "cliente@nexofood.lat");

        MpOrderRequest mpOrderRequest = buildMpOrderRequest(
                savedPayment.getId(),
                tenant,
                customer,
                customerEmail,
                draft
        );

        MpOrderResponse mpResponse = mercadoPagoClient.createOrder(
                accessToken,
                savedPayment.getId().toString(),
                mpOrderRequest
        );

        if (mpResponse == null || mpResponse.id() == null || mpResponse.checkoutUrl() == null) {
            throw new PaymentGatewayException("Mercado Pago no devolvió un enlace de pago válido (checkout_url)");
        }

        savedPayment.setMpOrderId(mpResponse.id());
        savedPayment.setCheckoutUrl(mpResponse.checkoutUrl());
        savedPayment.setStatusDetail(mpResponse.statusDetail());
        if (mpResponse.rawJson() != null) {
            savedPayment.setRawResponse(paymentMapper.sanitizePaymentResponse(mpResponse.rawJson()));
        }

        Payment updatedPayment = paymentRepository.save(savedPayment);

        return CheckoutPaymentResponse.builder()
                .paymentId(updatedPayment.getId())
                .mpOrderId(updatedPayment.getMpOrderId())
                .checkoutUrl(updatedPayment.getCheckoutUrl())
                .status(updatedPayment.getStatus())
                .amount(updatedPayment.getAmount())
                .currency(updatedPayment.getCurrency())
                .expiresAt(updatedPayment.getExpiresAt())
                .build();
    }

    @Override
    @Transactional
    public void processMpOrderNotification(String mpOrderId) {
        if (mpOrderId == null || mpOrderId.isBlank()) {
            return;
        }

        Optional<Payment> paymentOpt = paymentRepository.findByMpOrderIdForUpdate(mpOrderId)
                .or(() -> paymentRepository.findByMpOrderId(mpOrderId));

        if (paymentOpt.isEmpty()) {
            log.debug("Notificación de Mercado Pago ignorada: mpOrderId={} no corresponde a ningún pago local", mpOrderId);
            return;
        }

        Payment payment = paymentOpt.get();
        Tenant tenant = payment.getTenant();
        UUID previousTenantContext = TenantContext.getTenantId();
        try {
            if (tenant != null && tenant.getId() != null) {
                TenantContext.setTenantId(tenant.getId());
                if (tenantConnectionPreparer != null) {
                    tenantConnectionPreparer.setTenantContext(tenant.getId());
                }
            }

            String accessToken = oauthService.getValidAccessToken(tenant);
            MpOrderResponse mpOrder = mercadoPagoClient.getOrder(accessToken, mpOrderId);
            if (mpOrder == null) {
                return;
            }

            if (mpOrder.externalReference() != null
                    && !mpOrder.externalReference().isBlank()
                    && !mpOrder.externalReference().equals(payment.getId().toString())) {
                log.error("[SECURITY] Discrepancia de external_reference en mpOrderId={}: esperado={}, recibido={}",
                        mpOrderId, payment.getId(), mpOrder.externalReference());
                return;
            }

            PaymentStatus newStatus = MpOrderStatusMapper.toPaymentStatus(mpOrder.status(), mpOrder.statusDetail());
            payment.setStatusDetail(mpOrder.statusDetail());

            if (mpOrder.firstPaymentId() != null) {
                payment.setMpPaymentId(mpOrder.firstPaymentId());
            }
            if (mpOrder.firstPaymentMethodId() != null) {
                payment.setPaymentMethod(mpOrder.firstPaymentMethodId());
            }
            if (mpOrder.rawJson() != null) {
                payment.setRawResponse(paymentMapper.sanitizePaymentResponse(mpOrder.rawJson()));
            }

            if (newStatus == PaymentStatus.APPROVED) {
                BigDecimal reportedAmount = mpOrder.totalPaidAmount() != null && mpOrder.totalPaidAmount().compareTo(BigDecimal.ZERO) > 0
                        ? mpOrder.totalPaidAmount()
                        : mpOrder.totalAmount();

                if (reportedAmount != null && reportedAmount.compareTo(payment.getAmount()) != 0) {
                    log.error("[SECURITY] Discrepancia de monto en mpOrderId={}: esperado={}, pagado={}",
                            mpOrderId, payment.getAmount(), reportedAmount);
                    return;
                }

                payment.setStatus(PaymentStatus.APPROVED);
                if (payment.getApprovedAt() == null) {
                    payment.setApprovedAt(OffsetDateTime.now());
                }

                if (payment.getOrder() == null) {
                    try {
                        Order createdOrder = orderService.createEntityFromApprovedPayment(payment);
                        payment.setOrder(createdOrder);
                        clearCustomerCartAfterApprovedPayment(tenant.getId(), payment.getCustomerId());
                        log.info("Orden {} ({}) generada exitosamente tras confirmación de pago {} (mpOrderId={})",
                                createdOrder.getId(), createdOrder.getOrderNumber(), payment.getId(), mpOrderId);
                    } catch (BadRequestException | ResourceNotFoundException ex) {
                        log.error("Fallo irrecuperable al crear orden para el pago aprobado {} (mpOrderId={}). Se ejecuta reembolso automático.",
                                payment.getId(), mpOrderId, ex);
                        releaseReservedStockIfNecessary(payment);
                        paymentRepository.save(payment);
                        paymentRefundService.refundPaymentDirectly(payment, "order_creation_failed: " + ex.getMessage());
                        return;
                    }
                }
            } else if (newStatus == PaymentStatus.REFUNDED) {
                payment.setStatus(PaymentStatus.REFUNDED);
                if (payment.getRefundedAt() == null) {
                    payment.setRefundedAt(OffsetDateTime.now());
                }
                Order linkedOrder = payment.getOrder();
                if (linkedOrder != null && linkedOrder.getStatus() == OrderStatus.PENDIENTE) {
                    orderService.cancelPendingOrderFromRefund(linkedOrder);
                } else if (linkedOrder == null) {
                    releaseReservedStockIfNecessary(payment);
                }
            } else if (payment.getStatus() != PaymentStatus.APPROVED && payment.getStatus() != PaymentStatus.REFUNDED) {
                payment.setStatus(newStatus);
                if ((newStatus == PaymentStatus.REJECTED
                        || newStatus == PaymentStatus.CANCELED
                        || newStatus == PaymentStatus.EXPIRED)
                        && payment.getOrder() == null) {
                    releaseReservedStockIfNecessary(payment);
                }
            }

            paymentRepository.save(payment);
            if (realtimeEventPublisher != null && tenant.getId() != null) {
                realtimeEventPublisher.publish(
                        tenant.getId(),
                        RealtimeTopic.PAYMENTS,
                        "PAYMENT_STATUS_UPDATED",
                        payment.getId(),
                        payment.getStatus() != null ? Map.of("status", payment.getStatus().name()) : null
                );
            }
        } finally {
            if (previousTenantContext == null) {
                TenantContext.clear();
            } else {
                TenantContext.setTenantId(previousTenantContext);
            }
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentStatusResponse getCustomerPaymentStatus(String slug, UUID paymentId) {
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = customer.getUser() != null && customer.getUser().getId() != null
                ? customer.getUser().getId()
                : customer.getId().getUserId();

        Payment payment = paymentRepository.findByIdAndTenantIdAndCustomerId(paymentId, tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Pago no encontrado en tu historial"));

        return PaymentStatusResponse.builder()
                .paymentId(payment.getId())
                .status(payment.getStatus())
                .statusDetail(payment.getStatusDetail())
                .orderId(payment.getOrder() != null ? payment.getOrder().getId() : null)
                .orderNumber(payment.getOrder() != null ? payment.getOrder().getOrderNumber() : null)
                .amount(payment.getAmount())
                .currency(payment.getCurrency())
                .approvedAt(payment.getApprovedAt())
                .refundedAt(payment.getRefundedAt())
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<PaymentResponse> findByTenantPaginated(
            UUID tenantId,
            PaymentStatus status,
            Pageable pageable
    ) {
        Page<Payment> page = status != null
                ? paymentRepository.findAllByTenantIdAndStatusOrderByCreatedAtDesc(tenantId, status, pageable)
                : paymentRepository.findAllByTenantIdOrderByCreatedAtDesc(tenantId, pageable);

        return PageResponse.from(page.map(paymentMapper::toResponse));
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentResponse findByOrderIdAndTenant(UUID orderId, UUID tenantId) {
        Payment payment = paymentRepository.findByOrderId(orderId)
                .filter(p -> p.getTenant() != null && tenantId.equals(p.getTenant().getId()))
                .orElseThrow(() -> new ResourceNotFoundException("No se encontró un pago para la orden: " + orderId));
        return paymentMapper.toResponse(payment);
    }

    private MpOrderRequest buildMpOrderRequest(
            UUID paymentId,
            Tenant tenant,
            TenantCustomer customer,
            String customerEmail,
            OrderDraft draft
    ) {
        String slug = tenant.getSlug();
        List<MpItem> mpItems = new ArrayList<>();
        if (draft.items() != null) {
            for (OrderDraftItem item : draft.items()) {
                BigDecimal lineTotal = item.lineTotalWithTax().setScale(2, RoundingMode.HALF_UP);
                String title = item.quantity() + "x " + item.productName();
                String description = (item.notes() != null && !item.notes().isBlank())
                        ? item.notes()
                        : item.productName();
                String externalCode = formatExternalCode(item.productId());
                mpItems.add(
                        MpItem.builder()
                                .externalCode(externalCode)
                                .title(title)
                                .description(description)
                                .categoryId("food")
                                .unitPrice(lineTotal.toPlainString())
                                .quantity(1)
                                .build()
                );
            }
        }

        if (draft.deliveryFee() != null && draft.deliveryFee().compareTo(BigDecimal.ZERO) > 0) {
            mpItems.add(
                    MpItem.builder()
                            .externalCode("DELIVERY_FEE")
                            .title("Costo de envío")
                            .description("Servicio de entrega a domicilio")
                            .categoryId("services")
                            .unitPrice(draft.deliveryFee().setScale(2, RoundingMode.HALF_UP).toPlainString())
                            .quantity(1)
                            .build()
            );
        }

        String paymentIdStr = paymentId.toString();
        String[] names = splitCustomerName(customer);

        return MpOrderRequest.builder()
                .type("online")
                .processingMode("manual")
                .totalAmount(draft.total().setScale(2, RoundingMode.HALF_UP).toPlainString())
                .externalReference(paymentIdStr)
                .expirationTime(properties.getOrderExpiration() != null ? properties.getOrderExpiration() : "PT30M")
                .payer(MpPayer.builder()
                        .email(customerEmail)
                        .firstName(names[0])
                        .lastName(names[1])
                        .build())
                .items(mpItems)
                .config(MpConfig.builder()
                        .statementDescriptor(buildStatementDescriptor(tenant.getName()))
                        .online(MpOnlineConfig.builder()
                                .successUrl(frontendProperties.buildOrderResultUrl(slug, paymentIdStr, "success"))
                                .pendingUrl(frontendProperties.buildOrderResultUrl(slug, paymentIdStr, "pending"))
                                .failureUrl(frontendProperties.buildOrderResultUrl(slug, paymentIdStr, "failure"))
                                .autoReturn("approved")
                                .build())
                        .build())
                .build();
    }

    private String formatExternalCode(UUID productId) {
        if (productId == null) {
            return "ITEM";
        }
        String raw = productId.toString().replace("-", "");
        return raw.length() > 30 ? raw.substring(0, 30) : raw;
    }

    private String[] splitCustomerName(TenantCustomer customer) {
        if (customer != null && customer.getUser() != null
                && customer.getUser().getFullName() != null
                && !customer.getUser().getFullName().isBlank()) {
            String[] parts = customer.getUser().getFullName().trim().split("\\s+", 2);
            String first = parts[0];
            String last = parts.length > 1 ? parts[1] : "Cliente";
            return new String[]{first, last};
        }
        return new String[]{"Cliente", "NexoFood"};
    }

    private String buildStatementDescriptor(String tenantName) {
        if (tenantName == null || tenantName.isBlank()) {
            return "NEXOFOOD";
        }
        String normalized = java.text.Normalizer.normalize(tenantName, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replaceAll("[^A-Za-z0-9 ]", "")
                .trim()
                .replaceAll("\\s+", " ")
                .toUpperCase();
        if (normalized.isBlank()) {
            return "NEXOFOOD";
        }
        return normalized.length() > 13 ? normalized.substring(0, 13).trim() : normalized;
    }

    private void cancelPreviousPendingAttempts(Tenant tenant, UUID customerUserId, String accessToken) {
        List<Payment> pendingPayments = paymentRepository.findAllByTenantIdAndCustomerIdAndStatusIn(
                tenant.getId(),
                customerUserId,
                List.of(PaymentStatus.PENDING)
        );

        for (Payment prev : pendingPayments) {
            Payment target = prev.getId() != null
                    ? paymentRepository.findByIdForUpdate(prev.getId()).orElse(prev)
                    : prev;
            if (target.getStatus() != PaymentStatus.PENDING) {
                continue;
            }
            if (target.getMpOrderId() != null && !target.getMpOrderId().isBlank()) {
                try {
                    mercadoPagoClient.cancelOrder(accessToken, "cancel-" + target.getId(), target.getMpOrderId());
                } catch (Exception ex) {
                    log.debug("No se pudo cancelar en MP el intento previo {}: {}", target.getMpOrderId(), ex.getMessage());
                }
            }
            if (Boolean.TRUE.equals(target.getStockReserved()) && target.getOrder() == null) {
                releaseReservedStockIfNecessary(target);
            }
            target.setStatus(PaymentStatus.CANCELED);
            target.setStatusDetail("replaced_by_new_checkout");
            paymentRepository.save(target);
            if (realtimeEventPublisher != null && target.getTenant() != null && target.getTenant().getId() != null) {
                realtimeEventPublisher.publish(target.getTenant().getId(), RealtimeTopic.PAYMENTS, "PAYMENT_CANCELED", target.getId(), null);
            }
        }
    }

    private void releaseReservedStockIfNecessary(Payment payment) {
        if (payment == null || !Boolean.TRUE.equals(payment.getStockReserved()) || payment.getOrder() != null) {
            return;
        }
        UUID tenantId = payment.getTenant() != null
                ? payment.getTenant().getId()
                : (payment.getCheckoutSnapshot() != null ? payment.getCheckoutSnapshot().tenantId() : null);
        Map<UUID, Integer> quantities = extractQuantitiesFromDraft(payment.getCheckoutSnapshot());
        if (productStockService != null && tenantId != null && !quantities.isEmpty()) {
            productStockService.restoreStock(tenantId, quantities);
        }
        payment.setStockReserved(false);
    }

    private Map<UUID, Integer> extractQuantitiesFromDraft(OrderDraft draft) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        if (draft == null || draft.items() == null) {
            return quantities;
        }
        for (OrderDraftItem item : draft.items()) {
            if (item != null && item.productId() != null && item.quantity() != null && item.quantity() > 0) {
                quantities.merge(item.productId(), item.quantity(), Integer::sum);
            }
        }
        return quantities;
    }

    private void clearCustomerCartAfterApprovedPayment(UUID tenantId, UUID customerUserId) {
        if (tenantId == null || customerUserId == null || cartRepository == null) {
            return;
        }
        cartRepository.findByTenantIdAndCustomerUserId(tenantId, customerUserId).ifPresent(cart -> {
            if (cart.getId() != null && cartItemRepository != null) {
                cartItemRepository.deleteAllByCartId(cart.getId());
            }
            cart.clear();
            cartRepository.save(cart);
        });
    }

    private Duration parseOrderExpirationDuration() {
        try {
            if (properties.getOrderExpiration() != null && !properties.getOrderExpiration().isBlank()) {
                return Duration.parse(properties.getOrderExpiration());
            }
        } catch (Exception ignored) {
        }
        return Duration.ofMinutes(30);
    }
}
