package lat.nexofood.api.modules.subscription.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.FrontendProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalResponse;
import lat.nexofood.api.modules.payment.web.mapper.PaymentMapper;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.scheduler.SubscriptionExpirationScheduler;
import lat.nexofood.api.modules.subscription.application.service.guard.SubscriptionGuard;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionBillingServiceImpl;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionServiceImpl;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPaymentRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPlanRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCreateRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionResponse;
import lat.nexofood.api.modules.subscription.web.mapper.SubscriptionMapper;
import lat.nexofood.api.modules.subscription.web.mapper.SubscriptionPlanMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SubscriptionTrialExpirationTest {

    @Mock
    private SubscriptionPlanRepository planRepository;

    @Mock
    private SubscriptionRepository subscriptionRepository;

    @Mock
    private SubscriptionPaymentRepository subscriptionPaymentRepository;

    @Mock
    private TenantRepository tenantRepository;

    @Mock
    private CurrentUserProvider currentUserProvider;

    @Mock
    private MercadoPagoClient mercadoPagoClient;

    private SubscriptionBillingServiceImpl billingService;
    private SubscriptionServiceImpl subscriptionService;
    private SubscriptionGuard subscriptionGuard;
    private SubscriptionExpirationScheduler expirationScheduler;

    @BeforeEach
    void setUp() {
        SubscriptionPlanMapper planMapper = new SubscriptionPlanMapper();
        SubscriptionMapper subscriptionMapper = new SubscriptionMapper(planMapper);
        billingService = new SubscriptionBillingServiceImpl(
                subscriptionRepository,
                planRepository,
                subscriptionPaymentRepository,
                tenantRepository,
                currentUserProvider,
                mercadoPagoClient,
                MercadoPagoProperties.builder().currency("PEN").build(),
                new FrontendProperties(),
                new PaymentMapper(),
                subscriptionMapper
        );
        subscriptionService = new SubscriptionServiceImpl(
                subscriptionRepository,
                planRepository,
                tenantRepository,
                currentUserProvider,
                subscriptionMapper,
                billingService
        );
        subscriptionGuard = new SubscriptionGuard(tenantRepository);
        expirationScheduler = new SubscriptionExpirationScheduler(subscriptionRepository, tenantRepository);
    }

    @Test
    @DisplayName("startTrial: fija endDate según trialDays del plan (no billingCycleDays) y requiere tarjeta autorizada")
    void startTrialSetsExactTrialDurationDays() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        int trialDays = 14;

        User user = User.builder().id(userId).email("owner@nexofood.lat").build();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(planId)
                .name("Plan Anual con Trial")
                .price(new BigDecimal("490.00"))
                .billingCycleDays(365)
                .trialDays(trialDays)
                .maxProducts(50)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(subscriptionRepository.existsByUserIdAndTrialUsedTrue(userId)).thenReturn(false);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(eq(userId), any()))
                .thenReturn(Optional.empty());
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(mercadoPagoClient.createPreapproval(any())).thenReturn(
                MpPreapprovalResponse.builder().id("preapp-trial-1").status("authorized").build()
        );
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });

        SubscriptionResponse response = subscriptionService.startTrial(
                SubscriptionCreateRequest.builder()
                        .planId(planId)
                        .cardTokenId("tok_trial_123")
                        .build()
        );

        assertEquals(SubscriptionStatus.TRIAL, response.status());
        assertNotNull(response.startDate());
        assertNotNull(response.endDate());
        assertEquals(trialDays, Duration.between(response.startDate(), response.endDate()).toDays());
        assertEquals(response.startDate().plusDays(trialDays), response.endDate());
    }

    @Test
    @DisplayName("startTrial: rechaza plan sin período de prueba gratuito (trialDays = 0)")
    void startTrialRejectsPlanWithoutFreeTrial() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();

        User user = User.builder().id(userId).email("owner@nexofood.lat").build();
        SubscriptionPlan planWithoutTrial = SubscriptionPlan.builder()
                .id(planId)
                .name("Plan Sin Trial")
                .price(new BigDecimal("39.00"))
                .billingCycleDays(30)
                .trialDays(0)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(subscriptionRepository.existsByUserIdAndTrialUsedTrue(userId)).thenReturn(false);
        when(planRepository.findById(planId)).thenReturn(Optional.of(planWithoutTrial));

        assertThrows(BadRequestException.class, () -> subscriptionService.startTrial(
                SubscriptionCreateRequest.builder()
                        .planId(planId)
                        .cardTokenId("tok_trial_123")
                        .build()
        ));
    }

    @Test
    @DisplayName("startTrial: evita trials infinitos cuando el usuario ya usó un trial anteriormente")
    void startTrialRejectsSecondTrialAfterPreviousTrialUsed() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        User user = User.builder().id(userId).email("owner@nexofood.lat").build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false, true);
        when(subscriptionRepository.existsByUserIdAndTrialUsedTrue(userId)).thenReturn(false);

        assertThrows(ResourceConflictException.class, () -> subscriptionService.startTrial(
                SubscriptionCreateRequest.builder()
                        .planId(planId)
                        .cardTokenId("tok_trial_123")
                        .build()
        ));

        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(subscriptionRepository.existsByUserIdAndTrialUsedTrue(userId)).thenReturn(true);

        assertThrows(ResourceConflictException.class, () -> subscriptionService.startTrial(
                SubscriptionCreateRequest.builder()
                        .planId(planId)
                        .cardTokenId("tok_trial_456")
                        .build()
        ));
    }

    @Test
    @DisplayName("SubscriptionGuard: permite acceso mientras el TRIAL está dentro de sus días vigentes")
    void guardAllowsAccessWhileTrialIsWithinDuration() {
        UUID tenantId = UUID.randomUUID();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Trial")
                .maxProducts(25)
                .build();

        Subscription activeTrial = Subscription.builder()
                .id(UUID.randomUUID())
                .plan(plan)
                .status(SubscriptionStatus.TRIAL)
                .startDate(OffsetDateTime.now().minusDays(3))
                .endDate(OffsetDateTime.now().plusDays(11))
                .build();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .subscription(activeTrial)
                .isActive(true)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        Subscription result = subscriptionGuard.assertActive(tenantId);
        SubscriptionPlan limits = subscriptionGuard.getLimits(tenantId);

        assertEquals(SubscriptionStatus.TRIAL, result.getStatus());
        assertEquals(25, limits.getMaxProducts());
    }

    @Test
    @DisplayName("SubscriptionGuard: bloquea inmediatamente cuando pasan los días de trial incluso antes del scheduler")
    void guardRejectsTrialAsSoonAsTrialDaysPass() {
        UUID tenantId = UUID.randomUUID();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Trial 14 días")
                .billingCycleDays(14)
                .maxProducts(25)
                .build();

        // Simula que el trial de 14 días comenzó hace 14 días y 1 minuto (ya venció)
        Subscription elapsedTrial = Subscription.builder()
                .id(UUID.randomUUID())
                .plan(plan)
                .status(SubscriptionStatus.TRIAL)
                .startDate(OffsetDateTime.now().minusDays(14).minusMinutes(1))
                .endDate(OffsetDateTime.now().minusMinutes(1))
                .build();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .subscription(elapsedTrial)
                .isActive(true)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        ResourceConflictException ex = assertThrows(
                ResourceConflictException.class,
                () -> subscriptionGuard.assertActive(tenantId)
        );
        assertEquals("La suscripción del restaurante no se encuentra vigente", ex.getMessage());
        assertThrows(ResourceConflictException.class, () -> subscriptionGuard.getLimits(tenantId));
    }

    @Test
    @DisplayName("SubscriptionGuard: bloquea acceso cuando el trial ya fue marcado como EXPIRED")
    void guardRejectsExpiredTrialStatus() {
        UUID tenantId = UUID.randomUUID();
        Subscription expiredTrial = Subscription.builder()
                .id(UUID.randomUUID())
                .status(SubscriptionStatus.EXPIRED)
                .startDate(OffsetDateTime.now().minusDays(15))
                .endDate(OffsetDateTime.now().minusDays(1))
                .build();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .subscription(expiredTrial)
                .isActive(false)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        assertThrows(ResourceConflictException.class, () -> subscriptionGuard.assertActive(tenantId));
    }

    @Test
    @DisplayName("Scheduler: finaliza TRIAL a EXPIRED y desactiva el tenant cuando pasan los días de trial")
    void schedulerExpiresTrialAndDeactivatesTenantAfterTrialDaysPass() {
        OffsetDateTime beforeRun = OffsetDateTime.now();

        Subscription expiredTrial = Subscription.builder()
                .id(UUID.randomUUID())
                .status(SubscriptionStatus.TRIAL)
                .startDate(beforeRun.minusDays(14).minusHours(1))
                .endDate(beforeRun.minusHours(1))
                .cancelAtPeriodEnd(false)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .subscription(expiredTrial)
                .isActive(true)
                .build();

        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of(expiredTrial));
        when(tenantRepository.findBySubscriptionId(expiredTrial.getId()))
                .thenReturn(Optional.of(tenant));

        int processed = expirationScheduler.processExpiredSubscriptions();
        OffsetDateTime afterRun = OffsetDateTime.now();

        assertEquals(1, processed);
        assertEquals(SubscriptionStatus.EXPIRED, expiredTrial.getStatus());
        assertFalse(tenant.getIsActive());
        verify(subscriptionRepository).save(expiredTrial);
        verify(tenantRepository).save(tenant);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<SubscriptionStatus>> statusesCaptor = ArgumentCaptor.forClass(Collection.class);
        ArgumentCaptor<OffsetDateTime> thresholdCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(subscriptionRepository).findAllByStatusInAndEndDateBefore(
                statusesCaptor.capture(),
                thresholdCaptor.capture()
        );

        assertTrue(statusesCaptor.getValue().contains(SubscriptionStatus.TRIAL));
        assertFalse(thresholdCaptor.getValue().isBefore(beforeRun));
        assertFalse(thresholdCaptor.getValue().isAfter(afterRun));
    }

    @Test
    @DisplayName("Scheduler: si el usuario solicitó cancelar al fin del trial (cancelAtPeriodEnd=true), pasa a CANCELED")
    void schedulerMarksTrialCanceledWhenCancelAtPeriodEndIsTrue() {
        Subscription trialToCancel = Subscription.builder()
                .id(UUID.randomUUID())
                .status(SubscriptionStatus.TRIAL)
                .startDate(OffsetDateTime.now().minusDays(15))
                .endDate(OffsetDateTime.now().minusDays(1))
                .cancelAtPeriodEnd(true)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .subscription(trialToCancel)
                .isActive(true)
                .build();

        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of(trialToCancel));
        when(tenantRepository.findBySubscriptionId(trialToCancel.getId()))
                .thenReturn(Optional.of(tenant));

        int processed = expirationScheduler.processExpiredSubscriptions();

        assertEquals(1, processed);
        assertEquals(SubscriptionStatus.CANCELED, trialToCancel.getStatus());
        assertFalse(trialToCancel.getCancelAtPeriodEnd());
        assertFalse(tenant.getIsActive());
    }

    @Test
    @DisplayName("Scheduler: no expira suscripciones cuando aún no han pasado los días de trial")
    void schedulerDoesNothingWhenNoTrialsHaveExpired() {
        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of());

        int processed = expirationScheduler.processExpiredSubscriptions();

        assertEquals(0, processed);
        verify(subscriptionRepository, never()).save(any());
        verify(tenantRepository, never()).save(any());
    }

    @Test
    @DisplayName("Ciclo completo de trial: inicia con duración de 14 días, funciona vigente y termina al pasar los 14 días")
    void fullTrialLifecycleEndsAfterTrialDaysPass() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        int trialDays = 14;

        User user = User.builder().id(userId).email("trial@nexofood.lat").build();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(planId)
                .name("Plan Emprendedor")
                .price(new BigDecimal("59.00"))
                .billingCycleDays(30)
                .trialDays(trialDays)
                .maxProducts(40)
                .isActive(true)
                .build();

        Subscription[] createdSubscription = new Subscription[1];
        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(subscriptionRepository.existsByUserIdAndTrialUsedTrue(userId)).thenReturn(false);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(eq(userId), any()))
                .thenReturn(Optional.empty());
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(mercadoPagoClient.createPreapproval(any())).thenReturn(
                MpPreapprovalResponse.builder().id("preapp-life-1").status("authorized").build()
        );
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            createdSubscription[0] = s;
            return s;
        });

        // 1. Inicia el trial
        SubscriptionResponse started = subscriptionService.startTrial(
                SubscriptionCreateRequest.builder()
                        .planId(planId)
                        .cardTokenId("tok_life_123")
                        .build()
        );
        Subscription trial = createdSubscription[0];
        assertEquals(SubscriptionStatus.TRIAL, started.status());
        assertEquals(trialDays, Duration.between(trial.getStartDate(), trial.getEndDate()).toDays());

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .subscription(trial)
                .isActive(true)
                .build();
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        // 2. Mientras está dentro de los 14 días, la suscripción está vigente y el tenant efectivamente activo
        assertDoesNotThrow(() -> subscriptionGuard.assertActive(tenantId));
        assertTrue(tenant.isEffectivelyActive());

        // 3. Pasan los 14 días de trial (simulamos desplazamiento temporal de 14 días + 1 segundo)
        trial.setStartDate(trial.getStartDate().minusDays(trialDays).minusSeconds(1));
        trial.setEndDate(trial.getEndDate().minusDays(trialDays).minusSeconds(1));

        // Guard y Tenant.isEffectivelyActive() ya rechazan acceso sin desfase incluso antes del scheduler
        assertFalse(tenant.isEffectivelyActive());
        assertThrows(ResourceConflictException.class, () -> subscriptionGuard.assertActive(tenantId));

        // 4. El scheduler procesa el vencimiento al pasar los días de trial
        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of(trial));
        when(tenantRepository.findBySubscriptionId(trial.getId()))
                .thenReturn(Optional.of(tenant));

        int processed = expirationScheduler.processExpiredSubscriptions();

        assertEquals(1, processed);
        assertEquals(SubscriptionStatus.EXPIRED, trial.getStatus());
        assertFalse(tenant.getIsActive());
        assertThrows(ResourceConflictException.class, () -> subscriptionGuard.assertActive(tenantId));
    }

    @Test
    @DisplayName("Cancelación de TRIAL vigente: cancela el preapproval en MP pero mantiene el acceso hasta fin del ciclo")
    void cancelActiveTrialKeepsAccessUntilPeriodEndsAndCancelsPreapproval() {
        UUID userId = UUID.randomUUID();
        UUID subId = UUID.randomUUID();
        User user = User.builder().id(userId).email("owner@nexofood.lat").build();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Pro")
                .trialDays(14)
                .build();

        Subscription activeTrial = Subscription.builder()
                .id(subId)
                .user(user)
                .plan(plan)
                .status(SubscriptionStatus.TRIAL)
                .mpPreapprovalId("preapp-trial-cancel")
                .mpPreapprovalStatus("authorized")
                .startDate(OffsetDateTime.now().minusDays(3))
                .endDate(OffsetDateTime.now().plusDays(11))
                .cancelAtPeriodEnd(false)
                .trialUsed(true)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .subscription(activeTrial)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(eq(userId), any()))
                .thenReturn(Optional.of(activeTrial));
        when(mercadoPagoClient.updatePreapprovalStatus("preapp-trial-cancel", "cancelled"))
                .thenReturn(MpPreapprovalResponse.builder().id("preapp-trial-cancel").status("cancelled").build());
        when(subscriptionRepository.save(activeTrial)).thenReturn(activeTrial);

        SubscriptionResponse canceled = subscriptionService.cancel();

        assertEquals(SubscriptionStatus.TRIAL, canceled.status());
        assertTrue(canceled.cancelAtPeriodEnd());
        assertTrue(tenant.getIsActive());
        assertTrue(tenant.isEffectivelyActive());
        verify(mercadoPagoClient).updatePreapprovalStatus("preapp-trial-cancel", "cancelled");
        verify(tenantRepository, never()).save(any());

        // Al terminar el ciclo, el scheduler pasa a CANCELED y desactiva el tenant
        activeTrial.setEndDate(OffsetDateTime.now().minusMinutes(1));
        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of(activeTrial));
        when(tenantRepository.findBySubscriptionId(subId)).thenReturn(Optional.of(tenant));

        expirationScheduler.processExpiredSubscriptions();

        assertEquals(SubscriptionStatus.CANCELED, activeTrial.getStatus());
        assertFalse(activeTrial.getCancelAtPeriodEnd());
        assertFalse(tenant.getIsActive());
    }
}
