package lat.nexofood.api.modules.subscription.application.service.subscription;

import lat.nexofood.api.common.config.TenantConnectionPreparer;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.PaymentGatewayException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.FrontendProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpAuthorizedPaymentResponse;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalRequest;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalRequest.MpAutoRecurring;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalResponse;
import lat.nexofood.api.modules.payment.web.mapper.PaymentMapper;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPayment;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPaymentStatus;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPaymentRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPlanRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCheckoutRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionCheckoutResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionPaymentConfigResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionPaymentResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionResponse;
import lat.nexofood.api.modules.subscription.web.mapper.SubscriptionMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
public class SubscriptionBillingServiceImpl implements SubscriptionBillingService {

    private final SubscriptionRepository subscriptionRepository;
    private final SubscriptionPlanRepository planRepository;
    private final SubscriptionPaymentRepository subscriptionPaymentRepository;
    private final TenantRepository tenantRepository;
    private final CurrentUserProvider currentUserProvider;
    private final MercadoPagoClient mercadoPagoClient;
    private final MercadoPagoProperties properties;
    private final FrontendProperties frontendProperties;
    private final PaymentMapper paymentMapper;
    private final SubscriptionMapper subscriptionMapper;
    private final ProductRepository productRepository;
    private final TenantConnectionPreparer tenantConnectionPreparer;

    @Autowired
    public SubscriptionBillingServiceImpl(
            SubscriptionRepository subscriptionRepository,
            SubscriptionPlanRepository planRepository,
            SubscriptionPaymentRepository subscriptionPaymentRepository,
            TenantRepository tenantRepository,
            CurrentUserProvider currentUserProvider,
            MercadoPagoClient mercadoPagoClient,
            MercadoPagoProperties properties,
            FrontendProperties frontendProperties,
            PaymentMapper paymentMapper,
            SubscriptionMapper subscriptionMapper,
            @Autowired(required = false) ProductRepository productRepository,
            @Autowired(required = false) TenantConnectionPreparer tenantConnectionPreparer
    ) {
        this.subscriptionRepository = subscriptionRepository;
        this.planRepository = planRepository;
        this.subscriptionPaymentRepository = subscriptionPaymentRepository;
        this.tenantRepository = tenantRepository;
        this.currentUserProvider = currentUserProvider;
        this.mercadoPagoClient = mercadoPagoClient;
        this.properties = properties;
        this.frontendProperties = frontendProperties;
        this.paymentMapper = paymentMapper;
        this.subscriptionMapper = subscriptionMapper;
        this.productRepository = productRepository;
        this.tenantConnectionPreparer = tenantConnectionPreparer;
    }

    public SubscriptionBillingServiceImpl(
            SubscriptionRepository subscriptionRepository,
            SubscriptionPlanRepository planRepository,
            SubscriptionPaymentRepository subscriptionPaymentRepository,
            TenantRepository tenantRepository,
            CurrentUserProvider currentUserProvider,
            MercadoPagoClient mercadoPagoClient,
            MercadoPagoProperties properties,
            FrontendProperties frontendProperties,
            PaymentMapper paymentMapper,
            SubscriptionMapper subscriptionMapper
    ) {
        this(
                subscriptionRepository,
                planRepository,
                subscriptionPaymentRepository,
                tenantRepository,
                currentUserProvider,
                mercadoPagoClient,
                properties,
                frontendProperties,
                paymentMapper,
                subscriptionMapper,
                null,
                null
        );
    }

    @Override
    public SubscriptionPaymentConfigResponse getPaymentConfig() {
        String rawPublicKey = properties.getPlatformPublicKey();
        String publicKey = (rawPublicKey != null && !rawPublicKey.isBlank()) ? rawPublicKey.trim() : null;
        String currency = (properties.getCurrency() != null && !properties.getCurrency().isBlank())
                ? properties.getCurrency().trim()
                : "PEN";

        return SubscriptionPaymentConfigResponse.builder()
                .publicKey(publicKey)
                .currency(currency)
                .cardPaymentsEnabled(publicKey != null)
                .build();
    }

    @Override
    @Transactional
    public SubscriptionResponse startTrialWithCard(User user, SubscriptionPlan plan, String cardTokenId, String payerEmail) {
        OffsetDateTime now = OffsetDateTime.now();
        int trialDays = plan.getTrialDays() != null ? plan.getTrialDays() : 0;
        OffsetDateTime trialEndDate = now.plusDays(trialDays);

        Subscription subscription = subscriptionRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(user.getId(), List.of(SubscriptionStatus.PENDING))
                .orElseGet(() -> Subscription.builder()
                        .user(user)
                        .plan(plan)
                        .status(SubscriptionStatus.PENDING)
                        .startDate(now)
                        .endDate(trialEndDate)
                        .cancelAtPeriodEnd(false)
                        .trialUsed(false)
                        .build());

        subscription.setPlan(plan);
        subscription.setStartDate(now);
        subscription.setEndDate(trialEndDate);
        subscription.setCancelAtPeriodEnd(false);
        subscription = subscriptionRepository.save(subscription);

        cancelPreviousPreapprovalIfNeeded(subscription, false);

        int cycleDays = resolveCycleDays(plan);
        FrequencyConfig frequencyConfig = resolveFrequency(cycleDays);
        String currency = resolveCurrency();
        String resolvedEmail = resolvePayerEmail(payerEmail, user);

        MpPreapprovalRequest mpRequest = MpPreapprovalRequest.builder()
                .reason("NexoFood - " + plan.getName() + " (Prueba gratuita)")
                .externalReference(subscription.getId().toString())
                .payerEmail(resolvedEmail)
                .cardTokenId(cardTokenId)
                .backUrl(frontendProperties.buildSubscriptionResultUrl(subscription.getId().toString()))
                .status("authorized")
                .autoRecurring(MpAutoRecurring.builder()
                        .frequency(frequencyConfig.frequency())
                        .frequencyType(frequencyConfig.frequencyType())
                        .transactionAmount(plan.getPrice())
                        .currencyId(currency)
                        .startDate(trialEndDate.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                        .build())
                .build();

        MpPreapprovalResponse mpResponse = mercadoPagoClient.createPreapproval(mpRequest);
        if (mpResponse == null || mpResponse.id() == null || mpResponse.id().isBlank()) {
            throw new PaymentGatewayException("Mercado Pago no devolvió un identificador válido para la suscripción de prueba");
        }

        String normalizedMpStatus = (mpResponse.status() != null && !mpResponse.status().isBlank())
                ? mpResponse.status().trim().toLowerCase(Locale.ROOT)
                : "pending";

        if (!"authorized".equals(normalizedMpStatus)) {
            throw new PaymentGatewayException(
                    "No se pudo autorizar la tarjeta para iniciar el período de prueba (estado: " + normalizedMpStatus + ")"
            );
        }

        subscription.setStatus(SubscriptionStatus.TRIAL);
        subscription.setTrialUsed(true);
        subscription.setStartDate(now);
        subscription.setEndDate(trialEndDate);
        subscription.setCancelAtPeriodEnd(false);
        subscription.setMpPreapprovalId(mpResponse.id());
        subscription.setMpPreapprovalStatus(normalizedMpStatus);

        Subscription saved = subscriptionRepository.save(subscription);
        log.info("Suscripción TRIAL iniciada con tarjeta {} (preapprovalId={}, fin del trial={}) para usuario {}",
                saved.getId(), saved.getMpPreapprovalId(), saved.getEndDate(), user.getId());
        return subscriptionMapper.toResponse(saved);
    }

    @Override
    @Transactional
    public SubscriptionCheckoutResponse startCheckout(UUID planId) {
        return startCheckout(SubscriptionCheckoutRequest.builder()
                .planId(planId)
                .build());
    }

    @Override
    @Transactional
    public SubscriptionCheckoutResponse startCheckout(SubscriptionCheckoutRequest request) {
        if (request == null || request.planId() == null) {
            throw new BadRequestException("El ID del plan es obligatorio");
        }

        User user = currentUserProvider.getCurrentUser();

        SubscriptionPlan plan = planRepository.findById(request.planId())
                .orElseThrow(() -> new ResourceNotFoundException("Plan de suscripción no encontrado"));

        if (!Boolean.TRUE.equals(plan.getIsActive())) {
            throw new BadRequestException("El plan de suscripción seleccionado no está disponible");
        }

        Subscription subscription = resolveOrCreateSubscriptionForCheckout(user, plan);

        // Si tenía un preapproval anterior (pending o authorized por cambio de plan), intentamos cancelarlo antes de generar uno nuevo
        cancelPreviousPreapprovalIfNeeded(subscription, true);

        int cycleDays = resolveCycleDays(plan);
        FrequencyConfig frequencyConfig = resolveFrequency(cycleDays);

        // Si el usuario está en TRIAL o ACTIVE vigente (ej. cambio de plan), diferimos el próximo cobro hasta el fin del período actual
        String startDateIso = null;
        OffsetDateTime now = OffsetDateTime.now();
        if ((subscription.getStatus() == SubscriptionStatus.TRIAL
                || subscription.getStatus() == SubscriptionStatus.ACTIVE)
                && subscription.getEndDate() != null
                && subscription.getEndDate().isAfter(now)) {
            startDateIso = subscription.getEndDate().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        }

        String currency = resolveCurrency();
        String payerEmail = resolvePayerEmail(request.payerEmail(), user);

        boolean isDirectCardCheckout = request.cardTokenId() != null && !request.cardTokenId().isBlank();
        String normalizedCardTokenId = isDirectCardCheckout ? request.cardTokenId().trim() : null;
        String requestedMpStatus = isDirectCardCheckout ? "authorized" : "pending";

        MpPreapprovalRequest mpRequest = MpPreapprovalRequest.builder()
                .reason("NexoFood - " + plan.getName())
                .externalReference(subscription.getId().toString())
                .payerEmail(payerEmail)
                .cardTokenId(normalizedCardTokenId)
                .backUrl(frontendProperties.buildSubscriptionResultUrl(subscription.getId().toString()))
                .status(requestedMpStatus)
                .autoRecurring(MpAutoRecurring.builder()
                        .frequency(frequencyConfig.frequency())
                        .frequencyType(frequencyConfig.frequencyType())
                        .transactionAmount(plan.getPrice())
                        .currencyId(currency)
                        .startDate(startDateIso)
                        .build())
                .build();

        MpPreapprovalResponse mpResponse = mercadoPagoClient.createPreapproval(mpRequest);
        if (isDirectCardCheckout) {
            if (mpResponse == null || mpResponse.id() == null || mpResponse.id().isBlank()) {
                throw new PaymentGatewayException("Mercado Pago no devolvió un identificador válido para la suscripción");
            }
        } else {
            if (mpResponse == null
                    || mpResponse.id() == null
                    || mpResponse.id().isBlank()
                    || mpResponse.initPoint() == null
                    || mpResponse.initPoint().isBlank()) {
                throw new PaymentGatewayException("Mercado Pago no devolvió un enlace válido para la suscripción (init_point)");
            }
        }

        String normalizedMpStatus = (mpResponse.status() != null && !mpResponse.status().isBlank())
                ? mpResponse.status().trim().toLowerCase(Locale.ROOT)
                : "pending";

        subscription.setMpPreapprovalId(mpResponse.id());
        subscription.setMpPreapprovalStatus(normalizedMpStatus);

        boolean activatedNow = isDirectCardCheckout && "authorized".equals(normalizedMpStatus);
        if (activatedNow) {
            applyAuthorizedActivation(subscription, now, cycleDays);
        }

        Subscription saved = subscriptionRepository.save(subscription);

        if (activatedNow) {
            reactivateTenantIfLinked(saved.getId());
            log.info("Suscripción {} activada inmediatamente mediante tarjeta tokenizada (preapprovalId={})",
                    saved.getId(), saved.getMpPreapprovalId());
        }

        return SubscriptionCheckoutResponse.builder()
                .subscriptionId(saved.getId())
                .planId(plan.getId())
                .mpPreapprovalId(saved.getMpPreapprovalId())
                .initPoint(mpResponse.initPoint())
                .status(saved.getStatus())
                .mpPreapprovalStatus(saved.getMpPreapprovalStatus())
                .build();
    }

    @Override
    @Transactional
    public void processPreapprovalNotification(String preapprovalId) {
        if (preapprovalId == null || preapprovalId.isBlank()) {
            return;
        }

        MpPreapprovalResponse mpPreapproval;
        try {
            mpPreapproval = mercadoPagoClient.getPreapproval(preapprovalId);
        } catch (PaymentGatewayException ex) {
            if (ex.getGatewayStatus() == 404) {
                log.info("Notificación de preapproval ignorada (ID {} no existe en Mercado Pago, ej. simulación de panel)", preapprovalId);
                return;
            }
            throw ex;
        }
        if (mpPreapproval == null) {
            return;
        }

        Optional<Subscription> subscriptionOpt = findSubscriptionForPreapproval(
                preapprovalId,
                mpPreapproval.externalReference()
        );
        if (subscriptionOpt.isEmpty()) {
            log.debug("Notificación de preapproval ignorada: {} no corresponde a ninguna suscripción local", preapprovalId);
            return;
        }

        Subscription subscription = subscriptionOpt.get();
        subscription.setMpPreapprovalId(preapprovalId);
        String mpStatus = mpPreapproval.status() != null
                ? mpPreapproval.status().trim().toLowerCase(Locale.ROOT)
                : "";
        subscription.setMpPreapprovalStatus(mpStatus);

        OffsetDateTime now = OffsetDateTime.now();
        int cycleDays = subscription.getPlan() != null && subscription.getPlan().getBillingCycleDays() != null
                ? subscription.getPlan().getBillingCycleDays()
                : 30;

        switch (mpStatus) {
            case "authorized" -> {
                applyAuthorizedActivation(subscription, now, cycleDays);
                reactivateTenantIfLinked(subscription.getId());
                log.info("Suscripción {} activada con éxito (status=ACTIVE) tras autorización en Mercado Pago (preapprovalId={})",
                        subscription.getId(), preapprovalId);
            }
            case "paused" -> {
                if (subscription.getEndDate() != null && subscription.getEndDate().isBefore(now)) {
                    subscription.setStatus(SubscriptionStatus.PAST_DUE);
                    deactivateTenantIfLinked(subscription.getId());
                }
            }
            case "cancelled", "canceled" -> {
                // Si tiene período vigente (TRIAL o ACTIVE), mantenemos acceso abierto hasta endDate (cancel-at-period-end)
                if ((subscription.getStatus() == SubscriptionStatus.ACTIVE
                        || subscription.getStatus() == SubscriptionStatus.TRIAL)
                        && subscription.getEndDate() != null
                        && subscription.getEndDate().isAfter(now)) {
                    subscription.setCancelAtPeriodEnd(true);
                } else {
                    subscription.setStatus(SubscriptionStatus.CANCELED);
                    deactivateTenantIfLinked(subscription.getId());
                }
            }
            default -> {
                // pending: mantiene su estado actual (TRIAL o PENDING)
            }
        }

        subscriptionRepository.save(subscription);
    }

    @Override
    @Transactional
    public void processAuthorizedPaymentNotification(String authorizedPaymentId) {
        if (authorizedPaymentId == null || authorizedPaymentId.isBlank()) {
            return;
        }

        MpAuthorizedPaymentResponse mpAuthPayment;
        try {
            mpAuthPayment = mercadoPagoClient.getAuthorizedPayment(authorizedPaymentId);
        } catch (PaymentGatewayException ex) {
            if (ex.getGatewayStatus() == 404) {
                log.info("Notificación de cobro recurrente ignorada (ID {} no existe en Mercado Pago, ej. simulación de panel)", authorizedPaymentId);
                return;
            }
            throw ex;
        }
        if (mpAuthPayment == null) {
            return;
        }

        Optional<Subscription> subscriptionOpt = findSubscriptionForPreapproval(
                mpAuthPayment.preapprovalId(),
                mpAuthPayment.externalReference()
        );
        if (subscriptionOpt.isEmpty()) {
            log.debug("Cobro recurrente {} ignorado: no se encontró suscripción asociada", authorizedPaymentId);
            return;
        }

        Subscription subscription = subscriptionOpt.get();
        SubscriptionPayment subPayment = subscriptionPaymentRepository
                .findByMpAuthorizedPaymentId(authorizedPaymentId)
                .orElseGet(() -> SubscriptionPayment.builder()
                        .subscription(subscription)
                        .mpAuthorizedPaymentId(authorizedPaymentId)
                        .build());

        boolean wasAlreadyApproved = subPayment.getId() != null
                && subPayment.getStatus() == SubscriptionPaymentStatus.APPROVED;

        SubscriptionPaymentStatus mappedPaymentStatus = mapAuthorizedPaymentStatus(mpAuthPayment.effectiveStatus());
        subPayment.setStatus(mappedPaymentStatus);
        subPayment.setMpPaymentId(mpAuthPayment.paymentId());
        subPayment.setAmount(mpAuthPayment.transactionAmount() != null
                ? mpAuthPayment.transactionAmount()
                : subscription.getPlan().getPrice());
        subPayment.setCurrency(mpAuthPayment.currencyId() != null ? mpAuthPayment.currencyId() : "PEN");
        if (mpAuthPayment.rawJson() != null) {
            subPayment.setRawResponse(paymentMapper.sanitizePaymentResponse(mpAuthPayment.rawJson()));
        }

        OffsetDateTime paidAt = parseDateOrNow(mpAuthPayment.dateCreated());
        int cycleDays = subscription.getPlan() != null && subscription.getPlan().getBillingCycleDays() != null
                ? subscription.getPlan().getBillingCycleDays()
                : 30;

        if (mappedPaymentStatus == SubscriptionPaymentStatus.APPROVED && !wasAlreadyApproved) {
            subPayment.setPaidAt(paidAt);
            OffsetDateTime candidateEnd = paidAt.plusDays(cycleDays);
            OffsetDateTime currentEnd = subscription.getEndDate();
            OffsetDateTime newEndDate = (currentEnd != null && currentEnd.isAfter(candidateEnd))
                    ? currentEnd
                    : candidateEnd;

            subPayment.setPeriodEnd(newEndDate);
            subscription.setStatus(SubscriptionStatus.ACTIVE);
            subscription.setCancelAtPeriodEnd(false);
            subscription.setEndDate(newEndDate);
            subscriptionRepository.save(subscription);
            reactivateTenantIfLinked(subscription.getId());
        }

        subscriptionPaymentRepository.save(subPayment);
    }

    @Override
    @Transactional
    public void cancelPreapproval(Subscription subscription) {
        if (subscription == null
                || subscription.getMpPreapprovalId() == null
                || subscription.getMpPreapprovalId().isBlank()) {
            return;
        }
        try {
            MpPreapprovalResponse resp = mercadoPagoClient.updatePreapprovalStatus(
                    subscription.getMpPreapprovalId(),
                    "cancelled"
            );
            subscription.setMpPreapprovalStatus(resp != null && resp.status() != null ? resp.status() : "cancelled");
        } catch (PaymentGatewayException ex) {
            log.warn("Error al cancelar preapproval {} en Mercado Pago: {}",
                    subscription.getMpPreapprovalId(), ex.getMessage());
            throw ex;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<SubscriptionPaymentResponse> getMyPayments() {
        User user = currentUserProvider.getCurrentUser();
        Optional<Subscription> subOpt = subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(user.getId());
        if (subOpt.isEmpty()) {
            return List.of();
        }
        return subscriptionPaymentRepository
                .findAllBySubscriptionIdOrderByCreatedAtDesc(subOpt.get().getId())
                .stream()
                .map(this::toPaymentResponse)
                .toList();
    }

    @Override
    @Transactional
    public SubscriptionResponse syncMySubscription() {
        User user = currentUserProvider.getCurrentUser();
        Subscription subscription = subscriptionRepository
                .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(
                        user.getId(),
                        List.of(SubscriptionStatus.TRIAL, SubscriptionStatus.ACTIVE, SubscriptionStatus.PENDING)
                )
                .or(() -> subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(user.getId()))
                .orElseThrow(() -> new ResourceNotFoundException("No se encontró ninguna suscripción para el usuario"));

        if (subscription.getMpPreapprovalId() != null && !subscription.getMpPreapprovalId().isBlank()) {
            log.info("Sincronizando suscripción {} manualmente con Mercado Pago (preapprovalId={})",
                    subscription.getId(), subscription.getMpPreapprovalId());
            processPreapprovalNotification(subscription.getMpPreapprovalId());
            subscription = subscriptionRepository.findById(subscription.getId()).orElse(subscription);
        }

        return subscriptionMapper.toResponse(subscription);
    }

    private void cancelPreviousPreapprovalIfNeeded(Subscription subscription, boolean includeAuthorized) {
        if (subscription.getMpPreapprovalId() == null || subscription.getMpPreapprovalId().isBlank()) {
            return;
        }
        String prevStatus = subscription.getMpPreapprovalStatus();
        boolean shouldCancel = "pending".equalsIgnoreCase(prevStatus)
                || (includeAuthorized && "authorized".equalsIgnoreCase(prevStatus));
        if (!shouldCancel) {
            return;
        }
        try {
            mercadoPagoClient.updatePreapprovalStatus(subscription.getMpPreapprovalId(), "cancelled");
        } catch (Exception ex) {
            log.debug("No se pudo cancelar preapproval previo {}: {}", subscription.getMpPreapprovalId(), ex.getMessage());
        }
    }

    private int resolveCycleDays(SubscriptionPlan plan) {
        return plan.getBillingCycleDays() != null && plan.getBillingCycleDays() > 0
                ? plan.getBillingCycleDays()
                : 30;
    }

    private FrequencyConfig resolveFrequency(int cycleDays) {
        if (cycleDays % 30 == 0) {
            return new FrequencyConfig(cycleDays / 30, "months");
        }
        return new FrequencyConfig(cycleDays, "days");
    }

    private String resolveCurrency() {
        return properties.getCurrency() != null && !properties.getCurrency().isBlank()
                ? properties.getCurrency().trim()
                : "PEN";
    }

    private record FrequencyConfig(int frequency, String frequencyType) {}

    private String resolvePayerEmail(String requestedEmail, User user) {
        if (properties.getTestPayerEmail() != null && !properties.getTestPayerEmail().isBlank()) {
            return properties.getTestPayerEmail().trim();
        }
        if (requestedEmail != null && !requestedEmail.isBlank()) {
            return requestedEmail.trim();
        }
        return user.getEmail();
    }

    private void applyAuthorizedActivation(Subscription subscription, OffsetDateTime now, int cycleDays) {
        SubscriptionStatus previousStatus = subscription.getStatus();
        // Si está en TRIAL vigente, la autorización de tarjeta mantiene TRIAL hasta el primer cobro real en endDate
        if (previousStatus == SubscriptionStatus.TRIAL
                && subscription.getEndDate() != null
                && subscription.getEndDate().isAfter(now)) {
            subscription.setStatus(SubscriptionStatus.TRIAL);
            subscription.setCancelAtPeriodEnd(false);
            return;
        }

        boolean keepExistingEndDate = previousStatus == SubscriptionStatus.ACTIVE
                && subscription.getEndDate() != null
                && subscription.getEndDate().isAfter(now);

        subscription.setStatus(SubscriptionStatus.ACTIVE);
        subscription.setCancelAtPeriodEnd(false);
        if (!keepExistingEndDate) {
            subscription.setStartDate(now);
            subscription.setEndDate(now.plusDays(cycleDays));
        }
    }

    private void validatePlanDowngrade(Tenant tenant, SubscriptionPlan targetPlan) {
        if (tenant == null || targetPlan == null || targetPlan.getMaxProducts() == null || productRepository == null) {
            return;
        }
        if (tenantConnectionPreparer != null) {
            tenantConnectionPreparer.setTenantContext(tenant.getId());
        }
        long currentProducts = productRepository.countByTenantId(tenant.getId());
        if (currentProducts > targetPlan.getMaxProducts()) {
            throw new ResourceConflictException(
                    "No puedes cambiar al plan '" + targetPlan.getName() + "' porque tu restaurante tiene "
                            + currentProducts + " productos y este plan permite un máximo de "
                            + targetPlan.getMaxProducts() + ". Reduce tu catálogo antes de cambiar de plan."
            );
        }
    }

    private Subscription resolveOrCreateSubscriptionForCheckout(User user, SubscriptionPlan plan) {
        // 1. Si el usuario ya tiene un restaurante (relación 1:1 tenants.subscription_id), reutilizamos esa suscripción
        Optional<Tenant> existingTenantOpt = tenantRepository.findByOwnerId(user.getId());
        if (existingTenantOpt.isPresent() && existingTenantOpt.get().getSubscription() != null) {
            Tenant existingTenant = existingTenantOpt.get();
            Subscription tenantSub = existingTenant.getSubscription();
            boolean isSamePlan = tenantSub.getPlan() != null && tenantSub.getPlan().getId().equals(plan.getId());
            if (tenantSub.getStatus() == SubscriptionStatus.ACTIVE
                    && !Boolean.TRUE.equals(tenantSub.getCancelAtPeriodEnd())
                    && "authorized".equalsIgnoreCase(tenantSub.getMpPreapprovalStatus())
                    && tenantSub.getEndDate() != null
                    && tenantSub.getEndDate().isAfter(OffsetDateTime.now())
                    && isSamePlan) {
                throw new ResourceConflictException("Ya cuentas con una suscripción activa y autorizada para este plan");
            }
            validatePlanDowngrade(existingTenant, plan);
            tenantSub.setPlan(plan);
            return subscriptionRepository.save(tenantSub);
        }

        // 2. Si no tiene tenant, buscamos su última suscripción
        Optional<Subscription> latestSubOpt = subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(user.getId());
        if (latestSubOpt.isPresent()) {
            Subscription latest = latestSubOpt.get();
            boolean isSamePlan = latest.getPlan() != null && latest.getPlan().getId().equals(plan.getId());
            if (latest.getStatus() == SubscriptionStatus.ACTIVE
                    && !Boolean.TRUE.equals(latest.getCancelAtPeriodEnd())
                    && "authorized".equalsIgnoreCase(latest.getMpPreapprovalStatus())
                    && latest.getEndDate() != null
                    && latest.getEndDate().isAfter(OffsetDateTime.now())
                    && isSamePlan) {
                throw new ResourceConflictException("Ya cuentas con una suscripción activa y autorizada para este plan");
            }
            latest.setPlan(plan);
            if (latest.getStatus() != SubscriptionStatus.TRIAL && latest.getStatus() != SubscriptionStatus.ACTIVE) {
                latest.setStatus(SubscriptionStatus.PENDING);
            }
            return subscriptionRepository.save(latest);
        }

        // 3. Crear nueva suscripción en estado PENDING esperando autorización de Mercado Pago
        OffsetDateTime now = OffsetDateTime.now();
        int days = plan.getBillingCycleDays() != null ? plan.getBillingCycleDays() : 30;
        Subscription newSub = Subscription.builder()
                .plan(plan)
                .user(user)
                .status(SubscriptionStatus.PENDING)
                .startDate(now)
                .endDate(now.plusDays(days))
                .cancelAtPeriodEnd(false)
                .build();
        return subscriptionRepository.save(newSub);
    }

    private Optional<Subscription> findSubscriptionForPreapproval(String preapprovalId, String externalReference) {
        if (preapprovalId != null && !preapprovalId.isBlank()) {
            Optional<Subscription> byPreapproval = subscriptionRepository.findByMpPreapprovalId(preapprovalId);
            if (byPreapproval.isPresent()) {
                return byPreapproval;
            }
        }
        if (externalReference != null && !externalReference.isBlank()) {
            try {
                UUID subId = UUID.fromString(externalReference.trim());
                return subscriptionRepository.findById(subId);
            } catch (IllegalArgumentException ignored) {
            }
        }
        return Optional.empty();
    }

    private void reactivateTenantIfLinked(UUID subscriptionId) {
        tenantRepository.findBySubscriptionId(subscriptionId).ifPresent(tenant -> {
            if (Boolean.FALSE.equals(tenant.getIsActive())) {
                tenant.setIsActive(true);
                tenantRepository.save(tenant);
                log.info("Restaurante {} reactivado tras pago/autorización de suscripción {}",
                        tenant.getId(), subscriptionId);
            }
        });
    }

    private void deactivateTenantIfLinked(UUID subscriptionId) {
        tenantRepository.findBySubscriptionId(subscriptionId).ifPresent(tenant -> {
            if (Boolean.TRUE.equals(tenant.getIsActive())) {
                tenant.setIsActive(false);
                tenantRepository.save(tenant);
                log.info("Restaurante {} desactivado por estado de suscripción {}",
                        tenant.getId(), subscriptionId);
            }
        });
    }

    private SubscriptionPaymentStatus mapAuthorizedPaymentStatus(String rawStatus) {
        if (rawStatus == null) {
            return SubscriptionPaymentStatus.PENDING;
        }
        return switch (rawStatus.trim().toLowerCase(Locale.ROOT)) {
            case "approved", "processed" -> SubscriptionPaymentStatus.APPROVED;
            case "rejected", "cancelled", "canceled" -> SubscriptionPaymentStatus.REJECTED;
            case "refunded" -> SubscriptionPaymentStatus.REFUNDED;
            default -> SubscriptionPaymentStatus.PENDING;
        };
    }

    private OffsetDateTime parseDateOrNow(String isoDate) {
        if (isoDate != null && !isoDate.isBlank()) {
            try {
                return OffsetDateTime.parse(isoDate);
            } catch (Exception ignored) {
            }
        }
        return OffsetDateTime.now();
    }

    private SubscriptionPaymentResponse toPaymentResponse(SubscriptionPayment sp) {
        return SubscriptionPaymentResponse.builder()
                .id(sp.getId())
                .subscriptionId(sp.getSubscription() != null ? sp.getSubscription().getId() : null)
                .mpAuthorizedPaymentId(sp.getMpAuthorizedPaymentId())
                .mpPaymentId(sp.getMpPaymentId())
                .status(sp.getStatus())
                .amount(sp.getAmount())
                .currency(sp.getCurrency())
                .paidAt(sp.getPaidAt())
                .periodEnd(sp.getPeriodEnd())
                .createdAt(sp.getCreatedAt())
                .build();
    }
}
