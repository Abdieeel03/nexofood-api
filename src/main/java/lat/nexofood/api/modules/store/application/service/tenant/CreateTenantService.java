package lat.nexofood.api.modules.store.application.service.tenant;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lat.nexofood.api.modules.subscription.infrastructure.repository.SubscriptionRepository;
import lat.nexofood.api.modules.store.application.usecase.tenant.CreateTenantUseCase;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantMember;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.store.web.dto.request.TenantCreateRequest;
import lat.nexofood.api.modules.store.web.dto.response.TenantResponse;
import lat.nexofood.api.modules.store.web.mapper.TenantMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Set;

@Slf4j
@Service
public class CreateTenantService implements CreateTenantUseCase {

    public static final Set<String> RESERVED_SUBDOMAINS = Set.of(
            "www", "app", "api", "admin", "superadmin",
            "mail", "smtp", "imap", "cdn", "static", "assets",
            "docs", "status", "blog", "help", "support", "soporte",
            "auth", "login", "register", "store", "dashboard",
            "webhooks", "localhost"
    );

    private static final List<SubscriptionStatus> VALID_STATUSES = List.of(
            SubscriptionStatus.TRIAL,
            SubscriptionStatus.ACTIVE
    );

    private final TenantRepository tenantRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final SubscriptionRepository subscriptionRepository;
    private final CurrentUserProvider currentUserProvider;
    private final TenantMapper tenantMapper;
    private final TenantFiscalService tenantFiscalService;

    public CreateTenantService(
            TenantRepository tenantRepository,
            TenantMemberRepository tenantMemberRepository,
            SubscriptionRepository subscriptionRepository,
            CurrentUserProvider currentUserProvider,
            TenantMapper tenantMapper
    ) {
        this(tenantRepository, tenantMemberRepository, subscriptionRepository, currentUserProvider, tenantMapper, null);
    }

    @Autowired
    public CreateTenantService(
            TenantRepository tenantRepository,
            TenantMemberRepository tenantMemberRepository,
            SubscriptionRepository subscriptionRepository,
            CurrentUserProvider currentUserProvider,
            TenantMapper tenantMapper,
            @Autowired(required = false) TenantFiscalService tenantFiscalService
    ) {
        this.tenantRepository = tenantRepository;
        this.tenantMemberRepository = tenantMemberRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.currentUserProvider = currentUserProvider;
        this.tenantMapper = tenantMapper;
        this.tenantFiscalService = tenantFiscalService;
    }

    @Override
    @Transactional
    public TenantResponse execute(TenantCreateRequest request) {
        log.info("Creando tenant con slug: {}", request.slug());

        if (request.slug() != null && RESERVED_SUBDOMAINS.contains(request.slug().trim().toLowerCase(Locale.ROOT))) {
            throw new BadRequestException("El identificador de tienda '" + request.slug() + "' está reservado por el sistema.");
        }

        User owner = currentUserProvider.getCurrentUser();

        Subscription subscription;
        if (request.subscriptionId() != null) {
            subscription = subscriptionRepository.findById(request.subscriptionId())
                    .orElseThrow(() -> new BadRequestException("Suscripción no encontrada"));

            if (subscription.getUser() == null || !subscription.getUser().getId().equals(owner.getId())) {
                throw new ForbiddenException("La suscripción especificada no pertenece al usuario autenticado");
            }
        } else {
            subscription = subscriptionRepository
                    .findFirstByUserIdAndStatusInOrderByCreatedAtDesc(owner.getId(), VALID_STATUSES)
                    .orElseThrow(() -> new BadRequestException(
                            "No cuentas con una suscripción vigente para crear un restaurante"));
        }

        if (!VALID_STATUSES.contains(subscription.getStatus())
                || (subscription.getEndDate() != null && subscription.getEndDate().isBefore(OffsetDateTime.now()))) {
            throw new ResourceConflictException("La suscripción no está activa o se encuentra vencida");
        }

        if (tenantRepository.findBySubscriptionId(subscription.getId()).isPresent()) {
            throw new ResourceConflictException("La suscripción ya se encuentra vinculada a un restaurante");
        }

        if (tenantRepository.existsBySlug(request.slug())) {
            throw new ResourceConflictException("El slug ya está en uso por otro restaurante");
        }

        if (tenantRepository.existsByOwnerId(owner.getId())) {
            throw new ResourceConflictException("El usuario ya es propietario de un restaurante");
        }

        boolean deliveryEnabled = request.deliveryEnabled() == null || Boolean.TRUE.equals(request.deliveryEnabled());
        boolean takeawayEnabled = request.takeawayEnabled() == null || Boolean.TRUE.equals(request.takeawayEnabled());
        boolean dineInEnabled = request.dineInEnabled() == null || Boolean.TRUE.equals(request.dineInEnabled());
        if (!deliveryEnabled && !takeawayEnabled && !dineInEnabled) {
            throw new BadRequestException(
                    "Debe habilitar al menos una modalidad de atención (delivery, para llevar o consumo en local).");
        }

        java.math.BigDecimal effectiveDefaultFee = request.defaultDeliveryFee() != null
                ? request.defaultDeliveryFee()
                : java.math.BigDecimal.ZERO;
        if (request.maxDeliveryFee() != null && request.maxDeliveryFee().compareTo(effectiveDefaultFee) < 0) {
            throw new BadRequestException(
                    "La tarifa máxima de envío no puede ser menor a la tarifa base de envío.");
        }

        Tenant tenant = tenantMapper.toEntity(request, subscription, owner);
        if (tenantFiscalService != null) {
            tenantFiscalService.applyFiscalData(
                    tenant,
                    request.ruc(),
                    request.businessName(),
                    request.fiscalAddress(),
                    request.allowInvoice()
            );
        }
        Tenant savedTenant = tenantRepository.save(tenant);

        // Crear automáticamente el TenantMember con rol OWNER
        TenantMember ownerMember = TenantMember.builder()
                .tenant(savedTenant)
                .user(owner)
                .role(TenantStaffRole.OWNER)
                .isActive(true)
                .build();
        tenantMemberRepository.save(ownerMember);

        log.info("Tenant creado exitosamente con ID: {}", savedTenant.getId());
        return tenantMapper.toResponse(savedTenant);
    }
}
