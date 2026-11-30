package lat.nexofood.api.modules.subscription.application.service;

import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.scheduler.SubscriptionExpirationScheduler;
import lat.nexofood.api.modules.subscription.application.service.guard.SubscriptionGuard;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionServiceImpl;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPlanRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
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
    private TenantRepository tenantRepository;

    @Mock
    private CurrentUserProvider currentUserProvider;

    private SubscriptionServiceImpl subscriptionService;
    private SubscriptionGuard subscriptionGuard;
    private SubscriptionExpirationScheduler expirationScheduler;

    @BeforeEach
    void setUp() {
        SubscriptionPlanMapper planMapper = new SubscriptionPlanMapper();
        SubscriptionMapper subscriptionMapper = new SubscriptionMapper(planMapper);
        subscriptionService = new SubscriptionServiceImpl(
                subscriptionRepository,
                planRepository,
                tenantRepository,
                currentUserProvider,
                subscriptionMapper
        );
        subscriptionGuard = new SubscriptionGuard(tenantRepository);
        expirationScheduler = new SubscriptionExpirationScheduler(subscriptionRepository, tenantRepository);
    }

    @Test
    @DisplayName("startTrial: fija endDate exactamente según los días de trial del plan (billingCycleDays)")
    void startTrialSetsExactTrialDurationDays() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();
        int trialDays = 14;

        User user = User.builder().id(userId).email("owner@nexofood.lat").build();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(planId)
                .name("Plan Trial 14 días")
                .price(new BigDecimal("49.00"))
                .billingCycleDays(trialDays)
                .maxProducts(50)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription saved = inv.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });

        SubscriptionResponse response = subscriptionService.startTrial(planId);

        assertEquals(SubscriptionStatus.TRIAL, response.status());
        assertNotNull(response.startDate());
        assertNotNull(response.endDate());
        assertEquals(trialDays, Duration.between(response.startDate(), response.endDate()).toDays());
        assertEquals(response.startDate().plusDays(trialDays), response.endDate());
    }

    @Test
    @DisplayName("startTrial: usa 30 días por defecto cuando billingCycleDays es null")
    void startTrialDefaultsTo30DaysWhenBillingCycleDaysIsNull() {
        UUID userId = UUID.randomUUID();
        UUID planId = UUID.randomUUID();

        User user = User.builder().id(userId).email("owner@nexofood.lat").build();
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(planId)
                .name("Plan Sin Ciclo Explícito")
                .price(new BigDecimal("39.00"))
                .billingCycleDays(null)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription saved = inv.getArgument(0);
            saved.setId(UUID.randomUUID());
            return saved;
        });

        SubscriptionResponse response = subscriptionService.startTrial(planId);

        assertEquals(30, Duration.between(response.startDate(), response.endDate()).toDays());
        assertEquals(response.startDate().plusDays(30), response.endDate());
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
                .billingCycleDays(trialDays)
                .maxProducts(40)
                .isActive(true)
                .build();

        Subscription[] createdSubscription = new Subscription[1];
        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(subscriptionRepository.existsByUserIdAndStatusIn(eq(userId), any())).thenReturn(false);
        when(planRepository.findById(planId)).thenReturn(Optional.of(plan));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            createdSubscription[0] = s;
            return s;
        });

        // 1. Inicia el trial
        SubscriptionResponse started = subscriptionService.startTrial(planId);
        Subscription trial = createdSubscription[0];
        assertEquals(SubscriptionStatus.TRIAL, started.status());
        assertEquals(trialDays, Duration.between(trial.getStartDate(), trial.getEndDate()).toDays());

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .subscription(trial)
                .isActive(true)
                .build();
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        // 2. Mientras está dentro de los 14 días, la suscripción está vigente
        assertDoesNotThrow(() -> subscriptionGuard.assertActive(tenantId));

        // 3. Pasan los 14 días de trial (simulamos desplazamiento temporal de 14 días + 1 segundo)
        trial.setStartDate(trial.getStartDate().minusDays(trialDays).minusSeconds(1));
        trial.setEndDate(trial.getEndDate().minusDays(trialDays).minusSeconds(1));

        // Guard ya rechaza acceso por vencimiento de fecha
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
}
