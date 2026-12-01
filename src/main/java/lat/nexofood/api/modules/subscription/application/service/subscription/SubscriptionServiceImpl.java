package lat.nexofood.api.modules.subscription.application.service.subscription;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPlanRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCreateRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionResponse;
import lat.nexofood.api.modules.subscription.web.mapper.SubscriptionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

@Slf4j
@Service
public class SubscriptionServiceImpl implements SubscriptionService {

    private static final List<SubscriptionStatus> ACTIVE_STATUSES = List.of(
            SubscriptionStatus.TRIAL,
            SubscriptionStatus.ACTIVE
    );

    private static final List<SubscriptionStatus> PRIOR_SUBSCRIPTION_STATUSES = List.of(
            SubscriptionStatus.TRIAL,
            SubscriptionStatus.ACTIVE,
            SubscriptionStatus.EXPIRED,
            SubscriptionStatus.CANCELED,
            SubscriptionStatus.PAST_DUE
    );

    private static final List<SubscriptionStatus> PRIORITY_LOOKUP_STATUSES = List.of(
            SubscriptionStatus.TRIAL,
            SubscriptionStatus.ACTIVE,
            SubscriptionStatus.PENDING
    );

    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionPlanRepository planRepository;
    private final TenantRepository tenantRepository;
    private final CurrentUserProvider currentUserProvider;
    private final SubscriptionMapper subscriptionMapper;
    private final SubscriptionBillingService subscriptionBillingService;

    @Autowired
    public SubscriptionServiceImpl(
            SubscriptionRepository subscriptionRepository,
            SubscriptionPlanRepository planRepository,
            TenantRepository tenantRepository,
            CurrentUserProvider currentUserProvider,
            SubscriptionMapper subscriptionMapper,
            @Autowired(required = false) SubscriptionBillingService subscriptionBillingService
    ) {
        this.subscriptionRepository = subscriptionRepository;
        this.planRepository = planRepository;
        this.tenantRepository = tenantRepository;
        this.currentUserProvider = currentUserProvider;
        this.subscriptionMapper = subscriptionMapper;
        this.subscriptionBillingService = subscriptionBillingService;
    }

    public SubscriptionServiceImpl(
            SubscriptionRepository subscriptionRepository,
            SubscriptionPlanRepository planRepository,
            TenantRepository tenantRepository,
            CurrentUserProvider currentUserProvider,
            SubscriptionMapper subscriptionMapper
    ) {
        this(
                subscriptionRepository,
                planRepository,
                tenantRepository,
                currentUserProvider,
                subscriptionMapper,
                null
        );
    }

    @Override
    @Transactional
    public SubscriptionResponse startTrial(SubscriptionCreateRequest request) {
        if (request == null || request.planId() == null) {
            throw new BadRequestException("El ID del plan es obligatorio");
        }

        User user = currentUserProvider.getCurrentUser();

        if (subscriptionRepository.existsByUserIdAndStatusIn(user.getId(), ACTIVE_STATUSES)) {
            throw new ResourceConflictException("El usuario ya cuenta con una suscripción vigente");
        }

        if (subscriptionRepository.existsByUserIdAndTrialUsedTrue(user.getId())
                || subscriptionRepository.existsByUserIdAndStatusIn(user.getId(), PRIOR_SUBSCRIPTION_STATUSES)) {
            throw new ResourceConflictException("Ya utilizaste tu período de prueba gratuito anteriormente");
        }

        SubscriptionPlan plan = planRepository.findById(request.planId())
                .orElseThrow(() -> new ResourceNotFoundException("Plan de suscripción no encontrado"));

        if (!Boolean.TRUE.equals(plan.getIsActive())) {
            throw new BadRequestException("El plan de suscripción seleccionado no está disponible");
        }

        if (!plan.hasFreeTrial()) {
            throw new BadRequestException("El plan seleccionado no cuenta con período de prueba gratuito");
        }

        OffsetDateTime now = OffsetDateTime.now();
        int trialDays = plan.getTrialDays() != null ? plan.getTrialDays() : 0;
        OffsetDateTime trialEndDate = now.plusDays(trialDays);

        Subscription subscription = subscriptionRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(user.getId(), List.of(SubscriptionStatus.PENDING))
                .orElseGet(() -> subscriptionMapper.toEntity(
                        plan,
                        user,
                        SubscriptionStatus.TRIAL,
                        now,
                        trialEndDate
                ));

        if (subscription.getId() != null
                && subscription.getMpPreapprovalId() != null
                && !subscription.getMpPreapprovalId().isBlank()
                && subscriptionBillingService != null) {
            try {
                subscriptionBillingService.cancelPreapproval(subscription);
            } catch (Exception ex) {
                log.debug("No se pudo cancelar preapproval previo {} al iniciar trial sin pago: {}",
                        subscription.getMpPreapprovalId(), ex.getMessage());
            }
            subscription.setMpPreapprovalId(null);
            subscription.setMpPreapprovalStatus(null);
        }

        subscription.setPlan(plan);
        subscription.setUser(user);
        subscription.setStatus(SubscriptionStatus.TRIAL);
        subscription.setTrialUsed(true);
        subscription.setStartDate(now);
        subscription.setEndDate(trialEndDate);
        subscription.setCancelAtPeriodEnd(false);

        Subscription saved = subscriptionRepository.save(subscription);
        log.info("Suscripción TRIAL iniciada sin método de pago {} (fin del trial={}) para usuario {}",
                saved.getId(), saved.getEndDate(), user.getId());
        return subscriptionMapper.toResponse(saved);
    }

    @Override
    @Transactional
    public SubscriptionResponse getMySubscription() {
        User user = currentUserProvider.getCurrentUser();

        Subscription subscription = subscriptionRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(user.getId(), PRIORITY_LOOKUP_STATUSES)
                .or(() -> subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(user.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("No se encontró ninguna suscripción para el usuario actual"));

        if (subscription.getStatus() == SubscriptionStatus.PENDING
                && subscription.getMpPreapprovalId() != null
                && !subscription.getMpPreapprovalId().isBlank()
                && subscriptionBillingService != null) {
            try {
                subscriptionBillingService.processPreapprovalNotification(subscription.getMpPreapprovalId());
                subscription = subscriptionRepository.findById(subscription.getId()).orElse(subscription);
            } catch (Exception ex) {
                log.debug("No se pudo auto-sincronizar suscripción {} en getMySubscription: {}",
                        subscription.getId(), ex.getMessage());
            }
        }

        return subscriptionMapper.toResponse(subscription);
    }

    @Override
    @Transactional
    public SubscriptionResponse cancel() {
        User user = currentUserProvider.getCurrentUser();

        Subscription subscription = subscriptionRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(user.getId(), ACTIVE_STATUSES)
                .orElseThrow(() -> new ResourceNotFoundException("No tienes una suscripción activa para cancelar"));

        if (subscription.getMpPreapprovalId() != null
                && !subscription.getMpPreapprovalId().isBlank()
                && subscriptionBillingService != null) {
            subscriptionBillingService.cancelPreapproval(subscription);
        }

        OffsetDateTime now = OffsetDateTime.now();
        // Si la suscripción (TRIAL o ACTIVE) tiene período vigente, mantenemos el acceso abierto hasta endDate
        if ((subscription.getStatus() == SubscriptionStatus.ACTIVE
                || subscription.getStatus() == SubscriptionStatus.TRIAL)
                && subscription.getEndDate() != null
                && subscription.getEndDate().isAfter(now)) {
            subscription.setCancelAtPeriodEnd(true);
            Subscription saved = subscriptionRepository.save(subscription);
            log.info("Suscripción {} ({}) programada para cancelación al fin del período ({}) para el usuario {}",
                    saved.getId(), saved.getStatus(), saved.getEndDate(), user.getId());
            return subscriptionMapper.toResponse(saved);
        }

        // En caso de suscripción ya vencida, se cancela y desactiva el restaurante de inmediato
        subscription.setStatus(SubscriptionStatus.CANCELED);
        subscription.setCancelAtPeriodEnd(false);
        Subscription saved = subscriptionRepository.save(subscription);

        tenantRepository.findBySubscriptionId(saved.getId()).ifPresent(tenant -> {
            tenant.setIsActive(false);
            tenantRepository.save(tenant);
            log.info("Restaurante {} desactivado por cancelación de suscripción {}", tenant.getId(), saved.getId());
        });

        log.info("Suscripción {} cancelada por el usuario {}", saved.getId(), user.getId());
        return subscriptionMapper.toResponse(saved);
    }
}
