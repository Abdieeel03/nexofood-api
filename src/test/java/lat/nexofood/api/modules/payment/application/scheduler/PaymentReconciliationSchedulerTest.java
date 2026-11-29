package lat.nexofood.api.modules.payment.application.scheduler;

import lat.nexofood.api.common.security.TenantContext;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.payment.application.service.OrderPaymentService;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionBillingService;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentReconciliationSchedulerTest {

    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private OrderPaymentService orderPaymentService;
    @Mock
    private SubscriptionRepository subscriptionRepository;
    @Mock
    private SubscriptionBillingService subscriptionBillingService;
    @Mock
    private ProductStockService productStockService;

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("reconcilePendingPayments: expira pagos PENDING con expiresAt vencido y restaura su stock reservado")
    void expiresOverduePendingPaymentsAndRestoresReservedStock() {
        PaymentReconciliationScheduler scheduler = new PaymentReconciliationScheduler(
                paymentRepository,
                orderPaymentService,
                subscriptionRepository,
                subscriptionBillingService,
                productStockService,
                null,
                null
        );

        UUID tenantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();
        Tenant tenant = Tenant.builder().id(tenantId).name("Burger Bros").build();

        OrderDraft snapshot = OrderDraft.builder()
                .tenantId(tenantId)
                .items(List.of(OrderDraftItem.builder().productId(productId).quantity(3).build()))
                .total(new BigDecimal("45.00"))
                .build();

        Payment expiredPending = Payment.builder()
                .id(paymentId)
                .tenant(tenant)
                .customerId(UUID.randomUUID())
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .amount(new BigDecimal("45.00"))
                .checkoutSnapshot(snapshot)
                .expiresAt(OffsetDateTime.now().minusMinutes(5))
                .build();

        when(paymentRepository.findTop100ByStatusInAndUpdatedAtBeforeAndCreatedAtAfter(any(), any(), any()))
                .thenReturn(List.of());
        when(paymentRepository.findTop100ByStatusAndExpiresAtBefore(eq(PaymentStatus.PENDING), any()))
                .thenReturn(List.of(expiredPending));
        when(paymentRepository.findById(paymentId)).thenReturn(Optional.of(expiredPending));
        when(subscriptionRepository.findAllByStatusAndMpPreapprovalIdIsNotNull(any())).thenReturn(List.of());

        int processed = scheduler.reconcilePendingPayments();

        assertThat(processed).isEqualTo(1);
        assertThat(expiredPending.getStatus()).isEqualTo(PaymentStatus.EXPIRED);
        assertThat(expiredPending.getStockReserved()).isFalse();
        assertThat(TenantContext.getTenantId()).isNull();
        verify(productStockService).restoreStock(tenantId, Map.of(productId, 3));
        verify(paymentRepository).save(expiredPending);
    }
}
