package lat.nexofood.api.modules.subscription.application.service;

import lat.nexofood.api.common.exception.PaymentGatewayException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.FrontendProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoProperties;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpAuthorizedPaymentResponse;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpAuthorizedPaymentResponse.MpPaymentSummary;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalRequest;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.dto.MpPreapprovalResponse;
import lat.nexofood.api.modules.payment.web.mapper.PaymentMapper;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.scheduler.SubscriptionExpirationScheduler;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionBillingServiceImpl;
import lat.nexofood.api.modules.subscription.application.service.subscription.SubscriptionServiceImpl;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPayment;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPaymentRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionPlanRepository;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCheckoutRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionCheckoutResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionPaymentConfigResponse;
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
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SubscriptionBillingServiceTest {

    @Mock
    private SubscriptionRepository subscriptionRepository;
    @Mock
    private SubscriptionPlanRepository planRepository;
    @Mock
    private SubscriptionPaymentRepository subscriptionPaymentRepository;
    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private MercadoPagoClient mercadoPagoClient;
    @Mock
    private ProductRepository productRepository;

    private MercadoPagoProperties properties;
    private SubscriptionBillingServiceImpl billingService;
    private SubscriptionServiceImpl subscriptionService;
    private SubscriptionExpirationScheduler expirationScheduler;

    private User owner;
    private SubscriptionPlan planPro;

    @BeforeEach
    void setUp() {
        properties = MercadoPagoProperties.builder().currency("PEN").build();
        FrontendProperties frontendProperties = new FrontendProperties();
        SubscriptionMapper subscriptionMapper = new SubscriptionMapper(new SubscriptionPlanMapper());

        billingService = new SubscriptionBillingServiceImpl(
                subscriptionRepository,
                planRepository,
                subscriptionPaymentRepository,
                tenantRepository,
                currentUserProvider,
                mercadoPagoClient,
                properties,
                frontendProperties,
                new PaymentMapper(),
                subscriptionMapper,
                productRepository,
                null
        );

        subscriptionService = new SubscriptionServiceImpl(
                subscriptionRepository,
                planRepository,
                tenantRepository,
                currentUserProvider,
                subscriptionMapper,
                billingService
        );

        expirationScheduler = new SubscriptionExpirationScheduler(subscriptionRepository, tenantRepository);

        owner = User.builder()
                .id(UUID.randomUUID())
                .email("owner@nexofood.lat")
                .fullName("Propietario")
                .build();

        planPro = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Pro")
                .price(new BigDecimal("49.90"))
                .billingCycleDays(30)
                .maxProducts(100)
                .isActive(true)
                .build();
    }

    @Test
    @DisplayName("startCheckout: reutiliza la suscripción del tenant en TRIAL y difiere start_date al fin del TRIAL")
    void startCheckoutReusesTenantTrialSubscriptionAndDefersStartDate() {
        OffsetDateTime trialEnd = OffsetDateTime.now().plusDays(10);
        Subscription trialSub = Subscription.builder()
                .id(UUID.randomUUID())
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.TRIAL)
                .startDate(OffsetDateTime.now().minusDays(5))
                .endDate(trialEnd)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .owner(owner)
                .subscription(trialSub)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planPro.getId())).thenReturn(Optional.of(planPro));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.of(tenant));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> inv.getArgument(0));

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-123")
                        .status("pending")
                        .initPoint("https://www.mercadopago.com.pe/subscriptions/checkout?preapproval_id=preapp-123")
                        .build()
        );

        SubscriptionCheckoutResponse response = billingService.startCheckout(planPro.getId());

        assertEquals(trialSub.getId(), response.subscriptionId());
        assertEquals("preapp-123", response.mpPreapprovalId());
        assertNotNull(reqCaptor.getValue().autoRecurring().startDate());
        assertEquals(1, reqCaptor.getValue().autoRecurring().frequency());
        assertEquals("months", reqCaptor.getValue().autoRecurring().frequencyType());
    }

    @Test
    @DisplayName("Webhooks de suscripción: authorized activa suscripción y cobro aprobado extiende endDate de forma idempotente")
    void preapprovalAndAuthorizedPaymentWebhooksActivateAndExtendSubscriptionIdempotently() {
        UUID subId = UUID.randomUUID();
        Subscription sub = Subscription.builder()
                .id(subId)
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.PAST_DUE)
                .mpPreapprovalId("preapp-123")
                .startDate(OffsetDateTime.now().minusDays(40))
                .endDate(OffsetDateTime.now().minusDays(10))
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .subscription(sub)
                .isActive(false)
                .build();

        when(mercadoPagoClient.getPreapproval("preapp-123")).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-123")
                        .status("authorized")
                        .externalReference(subId.toString())
                        .build()
        );
        when(subscriptionRepository.findByMpPreapprovalId("preapp-123")).thenReturn(Optional.of(sub));
        when(tenantRepository.findBySubscriptionId(subId)).thenReturn(Optional.of(tenant));

        billingService.processPreapprovalNotification("preapp-123");

        assertEquals(SubscriptionStatus.ACTIVE, sub.getStatus());
        assertTrue(tenant.getIsActive());
        assertTrue(sub.getEndDate().isAfter(OffsetDateTime.now().plusDays(25)));

        // Ahora llega un cobro recurrente autorizado
        when(mercadoPagoClient.getAuthorizedPayment("auth-pay-001")).thenReturn(
                MpAuthorizedPaymentResponse.builder()
                        .id("auth-pay-001")
                        .preapprovalId("preapp-123")
                        .status("processed")
                        .transactionAmount(new BigDecimal("49.90"))
                        .currencyId("PEN")
                        .payment(MpPaymentSummary.builder().id("pay-999").status("approved").build())
                        .build()
        );
        when(subscriptionPaymentRepository.findByMpAuthorizedPaymentId("auth-pay-001"))
                .thenReturn(Optional.empty());
        when(subscriptionPaymentRepository.save(any(SubscriptionPayment.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        billingService.processAuthorizedPaymentNotification("auth-pay-001");
        verify(subscriptionPaymentRepository).save(any(SubscriptionPayment.class));
    }

    @Test
    @DisplayName("Cancelación de suscripción pagada (cancel-at-period-end): cancela recurrencia en MP pero mantiene restaurante activo hasta que venza endDate")
    void cancelPaidSubscriptionKeepsTenantActiveUntilPeriodEnds() {
        UUID subId = UUID.randomUUID();
        Subscription activePaidSub = Subscription.builder()
                .id(subId)
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.ACTIVE)
                .mpPreapprovalId("preapp-555")
                .mpPreapprovalStatus("authorized")
                .startDate(OffsetDateTime.now().minusDays(10))
                .endDate(OffsetDateTime.now().plusDays(20))
                .cancelAtPeriodEnd(false)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .subscription(activePaidSub)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(any(), any()))
                .thenReturn(Optional.of(activePaidSub));
        when(mercadoPagoClient.updatePreapprovalStatus("preapp-555", "cancelled"))
                .thenReturn(MpPreapprovalResponse.builder().id("preapp-555").status("cancelled").build());
        when(subscriptionRepository.save(activePaidSub)).thenReturn(activePaidSub);

        SubscriptionResponse canceledResp = subscriptionService.cancel();

        // 1. Se mantiene ACTIVE con cancelAtPeriodEnd = true y el restaurante sigue activo
        assertEquals(SubscriptionStatus.ACTIVE, canceledResp.status());
        assertTrue(canceledResp.cancelAtPeriodEnd());
        assertTrue(tenant.getIsActive());
        verify(tenantRepository, never()).save(any());

        // 2. Cuando llega la fecha de fin de período, el scheduler la pasa a CANCELED y desactiva el restaurante
        activePaidSub.setEndDate(OffsetDateTime.now().minusMinutes(1));
        when(subscriptionRepository.findAllByStatusInAndEndDateBefore(any(), any()))
                .thenReturn(List.of(activePaidSub));
        when(tenantRepository.findBySubscriptionId(subId)).thenReturn(Optional.of(tenant));

        expirationScheduler.processExpiredSubscriptions();

        assertEquals(SubscriptionStatus.CANCELED, activePaidSub.getStatus());
        assertFalse(activePaidSub.getCancelAtPeriodEnd());
        assertFalse(tenant.getIsActive());
        verify(tenantRepository).save(tenant);
    }

    @Test
    @DisplayName("startCheckout (tarjeta directa): cardTokenId autorizado activa inmediatamente a ACTIVE, permite initPoint nulo y reactiva el tenant")
    void startCheckoutWithCardTokenActivatesImmediatelyAndReactivatesTenant() {
        UUID subId = UUID.randomUUID();
        Subscription pastDueSub = Subscription.builder()
                .id(subId)
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.PAST_DUE)
                .startDate(OffsetDateTime.now().minusDays(40))
                .endDate(OffsetDateTime.now().minusDays(10))
                .cancelAtPeriodEnd(true)
                .build();

        Tenant inactiveTenant = Tenant.builder()
                .id(UUID.randomUUID())
                .owner(owner)
                .subscription(pastDueSub)
                .isActive(false)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planPro.getId())).thenReturn(Optional.of(planPro));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.of(inactiveTenant));
        when(tenantRepository.findBySubscriptionId(subId)).thenReturn(Optional.of(inactiveTenant));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> inv.getArgument(0));

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-card-001")
                        .status("authorized")
                        .initPoint(null)
                        .build()
        );

        SubscriptionCheckoutRequest request = SubscriptionCheckoutRequest.builder()
                .planId(planPro.getId())
                .cardTokenId("  tok_mp_card_123  ")
                .build();

        SubscriptionCheckoutResponse response = billingService.startCheckout(request);

        MpPreapprovalRequest sent = reqCaptor.getValue();
        assertEquals("tok_mp_card_123", sent.cardTokenId());
        assertEquals("authorized", sent.status());
        assertEquals(owner.getEmail(), sent.payerEmail());
        assertEquals("NexoFood - Plan Pro", sent.reason());
        assertEquals(subId.toString(), sent.externalReference());
        assertNotNull(sent.backUrl());
        assertNull(sent.autoRecurring().startDate());

        assertEquals(subId, response.subscriptionId());
        assertEquals(planPro.getId(), response.planId());
        assertEquals("preapp-card-001", response.mpPreapprovalId());
        assertNull(response.initPoint());
        assertEquals(SubscriptionStatus.ACTIVE, response.status());
        assertEquals("authorized", response.mpPreapprovalStatus());

        assertEquals(SubscriptionStatus.ACTIVE, pastDueSub.getStatus());
        assertFalse(pastDueSub.getCancelAtPeriodEnd());
        assertTrue(pastDueSub.getEndDate().isAfter(OffsetDateTime.now().plusDays(25)));
        assertTrue(inactiveTenant.getIsActive());
        verify(tenantRepository).save(inactiveTenant);
    }

    @Test
    @DisplayName("startCheckout (tarjeta directa en TRIAL vigente): mantiene TRIAL y preserva fecha de fin del TRIAL hasta el primer cobro")
    void startCheckoutWithCardTokenOnActiveTrialPreservesTrialEndDate() {
        OffsetDateTime trialEnd = OffsetDateTime.now().plusDays(12);
        UUID subId = UUID.randomUUID();
        Subscription trialSub = Subscription.builder()
                .id(subId)
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.TRIAL)
                .startDate(OffsetDateTime.now().minusDays(2))
                .endDate(trialEnd)
                .build();

        Tenant tenant = Tenant.builder()
                .id(UUID.randomUUID())
                .owner(owner)
                .subscription(trialSub)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planPro.getId())).thenReturn(Optional.of(planPro));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.of(tenant));
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> inv.getArgument(0));

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-trial-card")
                        .status("authorized")
                        .initPoint(null)
                        .build()
        );

        SubscriptionCheckoutResponse response = billingService.startCheckout(
                SubscriptionCheckoutRequest.builder()
                        .planId(planPro.getId())
                        .cardTokenId("tok_trial_456")
                        .payerEmail("facturacion@restaurante.pe")
                        .build()
        );

        assertEquals(SubscriptionStatus.TRIAL, response.status());
        assertEquals("authorized", response.mpPreapprovalStatus());
        assertEquals(trialEnd, trialSub.getEndDate());
        assertNotNull(reqCaptor.getValue().autoRecurring().startDate());
        assertEquals("facturacion@restaurante.pe", reqCaptor.getValue().payerEmail());
    }

    @Test
    @DisplayName("startCheckout: usa payerEmail del request cuando testPayerEmail está vacío y prioriza testPayerEmail si está configurado")
    void startCheckoutResolvesPayerEmailPrecedence() {
        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planPro.getId())).thenReturn(Optional.of(planPro));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.empty());
        when(subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(owner.getId())).thenReturn(Optional.empty());
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            return s;
        });

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-email-1")
                        .status("authorized")
                        .build()
        );

        // 1. Sin testPayerEmail -> usa request.payerEmail (trimmed)
        billingService.startCheckout(SubscriptionCheckoutRequest.builder()
                .planId(planPro.getId())
                .cardTokenId("tok_email_1")
                .payerEmail("  pagador@custom.com  ")
                .build());
        assertEquals("pagador@custom.com", reqCaptor.getValue().payerEmail());

        // 2. Con testPayerEmail configurado -> prioriza testPayerEmail sobre request.payerEmail y user.email
        properties.setTestPayerEmail("  test_user_99@testuser.com  ");
        billingService.startCheckout(SubscriptionCheckoutRequest.builder()
                .planId(planPro.getId())
                .cardTokenId("tok_email_2")
                .payerEmail("pagador@custom.com")
                .build());
        assertEquals("test_user_99@testuser.com", reqCaptor.getValue().payerEmail());
    }

    @Test
    @DisplayName("startCheckout (fallback redirect sin cardTokenId): envía status=pending, respeta payerEmail y exige initPoint")
    void startCheckoutRedirectFallbackWithoutCardTokenRequiresInitPointAndHonorsPayerEmail() {
        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planPro.getId())).thenReturn(Optional.of(planPro));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.empty());
        when(subscriptionRepository.findFirstByUserIdOrderByCreatedAtDesc(owner.getId())).thenReturn(Optional.empty());
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            return s;
        });

        // 1. Si Mercado Pago no devuelve initPoint en modo redirect -> PaymentGatewayException
        when(mercadoPagoClient.createPreapproval(any())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-no-init")
                        .status("pending")
                        .initPoint(null)
                        .build()
        );

        SubscriptionCheckoutRequest redirectRequest = SubscriptionCheckoutRequest.builder()
                .planId(planPro.getId())
                .payerEmail("compras@restaurante.pe")
                .build();

        assertThrows(PaymentGatewayException.class, () -> billingService.startCheckout(redirectRequest));

        // 2. Con initPoint válido -> mantiene flujo redirect pending y respeta payerEmail
        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-redirect-1")
                        .status("pending")
                        .initPoint("https://www.mercadopago.com.pe/subscriptions/checkout?preapproval_id=preapp-redirect-1")
                        .build()
        );

        SubscriptionCheckoutResponse response = billingService.startCheckout(redirectRequest);

        assertNull(reqCaptor.getValue().cardTokenId());
        assertEquals("pending", reqCaptor.getValue().status());
        assertEquals("compras@restaurante.pe", reqCaptor.getValue().payerEmail());
        assertEquals(SubscriptionStatus.PENDING, response.status());
        assertEquals("pending", response.mpPreapprovalStatus());
        assertEquals("https://www.mercadopago.com.pe/subscriptions/checkout?preapproval_id=preapp-redirect-1", response.initPoint());
    }

    @Test
    @DisplayName("getPaymentConfig: devuelve publicKey, currency y cardPaymentsEnabled según MP_PLATFORM_PUBLIC_KEY")
    void getPaymentConfigReflectsPlatformPublicKey() {
        SubscriptionPaymentConfigResponse disabledConfig = billingService.getPaymentConfig();
        assertNull(disabledConfig.publicKey());
        assertEquals("PEN", disabledConfig.currency());
        assertFalse(disabledConfig.cardPaymentsEnabled());

        properties.setPlatformPublicKey("  APP_USR-platform-public-key-123  ");
        SubscriptionPaymentConfigResponse enabledConfig = billingService.getPaymentConfig();
        assertEquals("APP_USR-platform-public-key-123", enabledConfig.publicKey());
        assertEquals("PEN", enabledConfig.currency());
        assertTrue(enabledConfig.cardPaymentsEnabled());
    }

    @Test
    @DisplayName("startTrialWithCard: registra tarjeta, difiere primer cobro al fin del trial y marca trialUsed=true")
    void startTrialWithCardDefersChargeToTrialEndAndMarksTrialUsed() {
        planPro.setTrialDays(14);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(owner.getId(), List.of(SubscriptionStatus.PENDING)))
                .thenReturn(Optional.empty());

        Subscription[] savedHolder = new Subscription[1];
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            savedHolder[0] = s;
            return s;
        });

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-trial-card-001")
                        .status("authorized")
                        .build()
        );

        SubscriptionResponse response = billingService.startTrialWithCard(owner, planPro, "tok_trial_card", null);

        assertEquals(SubscriptionStatus.TRIAL, response.status());
        assertEquals("preapp-trial-card-001", response.mpPreapprovalId());
        assertTrue(savedHolder[0].getTrialUsed());
        assertEquals("tok_trial_card", reqCaptor.getValue().cardTokenId());
        assertEquals("authorized", reqCaptor.getValue().status());
        assertNotNull(reqCaptor.getValue().autoRecurring().startDate());
    }

    @Test
    @DisplayName("startTrialWithCard: rechaza si Mercado Pago no autoriza la tarjeta")
    void startTrialWithCardThrowsWhenMpDoesNotAuthorize() {
        planPro.setTrialDays(14);
        when(subscriptionRepository.findFirstByUserIdAndStatusInOrderByCreatedAtDesc(owner.getId(), List.of(SubscriptionStatus.PENDING)))
                .thenReturn(Optional.empty());
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> {
            Subscription s = inv.getArgument(0);
            if (s.getId() == null) {
                s.setId(UUID.randomUUID());
            }
            return s;
        });
        when(mercadoPagoClient.createPreapproval(any())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-trial-pending")
                        .status("pending")
                        .build()
        );

        assertThrows(PaymentGatewayException.class,
                () -> billingService.startTrialWithCard(owner, planPro, "tok_bad_card", null));
    }

    @Test
    @DisplayName("Cambio de plan (downgrade): rechaza en TRIAL y en ACTIVE si el restaurante supera maxProducts del plan destino")
    void startCheckoutRejectsDowngradeWhenProductsExceedTargetPlanLimit() {
        UUID tenantId = UUID.randomUUID();
        SubscriptionPlan planBasico = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Básico")
                .price(new BigDecimal("19.90"))
                .billingCycleDays(30)
                .maxProducts(10)
                .isActive(true)
                .build();

        Subscription activeSub = Subscription.builder()
                .id(UUID.randomUUID())
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.ACTIVE)
                .mpPreapprovalId("preapp-pro")
                .mpPreapprovalStatus("authorized")
                .startDate(OffsetDateTime.now().minusDays(5))
                .endDate(OffsetDateTime.now().plusDays(25))
                .cancelAtPeriodEnd(false)
                .build();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .owner(owner)
                .subscription(activeSub)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planBasico.getId())).thenReturn(Optional.of(planBasico));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.of(tenant));
        when(productRepository.countByTenantId(tenantId)).thenReturn(15L);

        assertThrows(ResourceConflictException.class,
                () -> billingService.startCheckout(planBasico.getId()));
        verify(mercadoPagoClient, never()).createPreapproval(any());

        // También rechaza en TRIAL
        activeSub.setStatus(SubscriptionStatus.TRIAL);
        assertThrows(ResourceConflictException.class,
                () -> billingService.startCheckout(planBasico.getId()));
        verify(mercadoPagoClient, never()).createPreapproval(any());
    }

    @Test
    @DisplayName("Cambio de plan (upgrade/downgrade válido): cancela preapproval anterior y crea nuevo diferido al fin del período")
    void startCheckoutAllowsValidPlanChangeDuringActiveSubscription() {
        UUID tenantId = UUID.randomUUID();
        OffsetDateTime currentEnd = OffsetDateTime.now().plusDays(20);
        SubscriptionPlan planEnterprise = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Enterprise")
                .price(new BigDecimal("149.90"))
                .billingCycleDays(30)
                .maxProducts(500)
                .isActive(true)
                .build();

        Subscription activeSub = Subscription.builder()
                .id(UUID.randomUUID())
                .user(owner)
                .plan(planPro)
                .status(SubscriptionStatus.ACTIVE)
                .mpPreapprovalId("preapp-old-pro")
                .mpPreapprovalStatus("authorized")
                .startDate(OffsetDateTime.now().minusDays(10))
                .endDate(currentEnd)
                .cancelAtPeriodEnd(false)
                .build();

        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .owner(owner)
                .subscription(activeSub)
                .isActive(true)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(planRepository.findById(planEnterprise.getId())).thenReturn(Optional.of(planEnterprise));
        when(tenantRepository.findByOwnerId(owner.getId())).thenReturn(Optional.of(tenant));
        when(productRepository.countByTenantId(tenantId)).thenReturn(20L);
        when(subscriptionRepository.save(any(Subscription.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mercadoPagoClient.updatePreapprovalStatus("preapp-old-pro", "cancelled"))
                .thenReturn(MpPreapprovalResponse.builder().id("preapp-old-pro").status("cancelled").build());

        ArgumentCaptor<MpPreapprovalRequest> reqCaptor = ArgumentCaptor.forClass(MpPreapprovalRequest.class);
        when(mercadoPagoClient.createPreapproval(reqCaptor.capture())).thenReturn(
                MpPreapprovalResponse.builder()
                        .id("preapp-new-ent")
                        .status("authorized")
                        .build()
        );

        SubscriptionCheckoutResponse response = billingService.startCheckout(
                SubscriptionCheckoutRequest.builder()
                        .planId(planEnterprise.getId())
                        .cardTokenId("tok_upgrade_999")
                        .build()
        );

        assertEquals(planEnterprise.getId(), response.planId());
        assertEquals("preapp-new-ent", response.mpPreapprovalId());
        assertNotNull(reqCaptor.getValue().autoRecurring().startDate());
        assertEquals(currentEnd, activeSub.getEndDate());
        verify(mercadoPagoClient).updatePreapprovalStatus("preapp-old-pro", "cancelled");
    }
}
