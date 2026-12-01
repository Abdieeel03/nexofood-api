package lat.nexofood.api.modules.payment.application.scheduler;

import lat.nexofood.api.common.config.TenantConnectionPreparer;
import lat.nexofood.api.common.security.TenantContext;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.payment.application.service.OrderPaymentService;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionBillingService;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
public class PaymentReconciliationScheduler {

    private static final List<PaymentStatus> RECONCILABLE_STATUSES = List.of(
            PaymentStatus.PENDING,
            PaymentStatus.IN_PROCESS,
            PaymentStatus.REFUND_PENDING
    );

    private final PaymentRepository paymentRepository;
    private final OrderPaymentService orderPaymentService;
    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionBillingService subscriptionBillingService;
    private final ProductStockService productStockService;
    private final TenantConnectionPreparer tenantConnectionPreparer;
    private final TransactionTemplate transactionTemplate;

    @Autowired
    public PaymentReconciliationScheduler(
            PaymentRepository paymentRepository,
            OrderPaymentService orderPaymentService,
            SubscriptionRepository subscriptionRepository,
            SubscriptionBillingService subscriptionBillingService,
            @Autowired(required = false) ProductStockService productStockService,
            @Autowired(required = false) TenantConnectionPreparer tenantConnectionPreparer,
            @Autowired(required = false) TransactionTemplate transactionTemplate
    ) {
        this.paymentRepository = paymentRepository;
        this.orderPaymentService = orderPaymentService;
        this.subscriptionRepository = subscriptionRepository;
        this.subscriptionBillingService = subscriptionBillingService;
        this.productStockService = productStockService;
        this.tenantConnectionPreparer = tenantConnectionPreparer;
        this.transactionTemplate = transactionTemplate;
    }

    public PaymentReconciliationScheduler(
            PaymentRepository paymentRepository,
            OrderPaymentService orderPaymentService,
            SubscriptionRepository subscriptionRepository,
            SubscriptionBillingService subscriptionBillingService
    ) {
        this(
                paymentRepository,
                orderPaymentService,
                subscriptionRepository,
                subscriptionBillingService,
                null,
                null,
                null
        );
    }

    @Scheduled(cron = "${mercadopago.reconciliation-cron:0 */5 * * * *}")
    public int reconcilePendingPayments() {
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime updatedBefore = now.minusMinutes(5);
        OffsetDateTime createdAfter = now.minusHours(48);

        List<Payment> stalePayments = paymentRepository.findTop100ByStatusInAndUpdatedAtBeforeAndCreatedAtAfter(
                RECONCILABLE_STATUSES,
                updatedBefore,
                createdAfter
        );

        int processed = 0;
        if (stalePayments != null) {
            for (Payment payment : stalePayments) {
                if (payment.getMpOrderId() != null && !payment.getMpOrderId().isBlank()) {
                    try {
                        orderPaymentService.processMpOrderNotification(payment.getMpOrderId());
                        processed++;
                    } catch (Exception ex) {
                        log.warn("Error reconciliando pago {} (mpOrderId={}): {}",
                                payment.getId(), payment.getMpOrderId(), ex.getMessage());
                    }
                }
            }
        }

        // Expirar pagos PENDING cuyo expiresAt ya venció y liberar su stock reservado
        try {
            List<Payment> expiredPayments = paymentRepository.findTop100ByStatusAndExpiresAtBefore(
                    PaymentStatus.PENDING,
                    now
            );
            if (expiredPayments != null) {
                for (Payment candidate : expiredPayments) {
                    try {
                        if (expirePendingPaymentAndRestoreStock(candidate, now)) {
                            processed++;
                        }
                    } catch (Exception ex) {
                        log.warn("Error expirando pago pendiente {}: {}",
                                candidate != null ? candidate.getId() : null, ex.getMessage());
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Error buscando pagos pendientes expirados: {}", ex.getMessage());
        }

        // Reconciliación periódica de suscripciones en estado PENDING
        try {
            List<Subscription> pendingSubscriptions = subscriptionRepository
                    .findAllByStatusAndMpPreapprovalIdIsNotNull(SubscriptionStatus.PENDING);
            if (pendingSubscriptions != null) {
                for (Subscription sub : pendingSubscriptions) {
                    if (sub.getMpPreapprovalId() != null && !sub.getMpPreapprovalId().isBlank()) {
                        try {
                            subscriptionBillingService.processPreapprovalNotification(sub.getMpPreapprovalId());
                            processed++;
                        } catch (Exception ex) {
                            log.warn("Error reconciliando suscripción {} (mpPreapprovalId={}): {}",
                                    sub.getId(), sub.getMpPreapprovalId(), ex.getMessage());
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.warn("Error buscando suscripciones pendientes para reconciliación: {}", ex.getMessage());
        }

        return processed;
    }

    private boolean expirePendingPaymentAndRestoreStock(Payment candidate, OffsetDateTime now) {
        if (candidate == null) {
            return false;
        }
        UUID tenantId = candidate.getTenant() != null
                ? candidate.getTenant().getId()
                : (candidate.getCheckoutSnapshot() != null ? candidate.getCheckoutSnapshot().tenantId() : null);

        UUID previousTenantContext = TenantContext.getTenantId();
        try {
            if (tenantId != null) {
                TenantContext.setTenantId(tenantId);
            }
            if (transactionTemplate != null) {
                Boolean result = transactionTemplate.execute(status -> {
                    if (tenantId != null && tenantConnectionPreparer != null) {
                        tenantConnectionPreparer.setTenantContext(tenantId);
                    }
                    Payment locked = candidate.getId() != null
                            ? paymentRepository.findByIdForUpdate(candidate.getId()).orElse(candidate)
                            : candidate;
                    return applyExpiration(locked, tenantId, now);
                });
                return Boolean.TRUE.equals(result);
            } else {
                if (tenantId != null && tenantConnectionPreparer != null) {
                    tenantConnectionPreparer.setTenantContext(tenantId);
                }
                Payment target = candidate.getId() != null
                        ? paymentRepository.findById(candidate.getId()).orElse(candidate)
                        : candidate;
                return applyExpiration(target, tenantId, now);
            }
        } finally {
            if (previousTenantContext == null) {
                TenantContext.clear();
            } else {
                TenantContext.setTenantId(previousTenantContext);
            }
        }
    }

    private boolean applyExpiration(Payment payment, UUID tenantId, OffsetDateTime now) {
        if (payment == null || payment.getStatus() != PaymentStatus.PENDING) {
            return false;
        }
        if (payment.getExpiresAt() != null && !payment.getExpiresAt().isBefore(now)) {
            return false;
        }
        if (Boolean.TRUE.equals(payment.getStockReserved()) && payment.getOrder() == null) {
            Map<UUID, Integer> quantities = extractQuantitiesFromDraft(payment.getCheckoutSnapshot());
            if (productStockService != null && tenantId != null && !quantities.isEmpty()) {
                productStockService.restoreStock(tenantId, quantities);
            }
            payment.setStockReserved(false);
        }
        payment.setStatus(PaymentStatus.EXPIRED);
        if (payment.getStatusDetail() == null || payment.getStatusDetail().isBlank()) {
            payment.setStatusDetail("expired");
        }
        paymentRepository.save(payment);
        return true;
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
}
