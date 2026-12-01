package lat.nexofood.api.modules.store.application.service.tenant;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.store.application.usecase.tenant.UpdateTenantUseCase;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.store.web.dto.request.TenantUpdateRequest;
import lat.nexofood.api.modules.store.web.dto.response.TenantResponse;
import lat.nexofood.api.modules.store.web.mapper.TenantMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalTime;
import java.util.UUID;

@Slf4j
@Service
public class UpdateTenantService implements UpdateTenantUseCase {

    private final TenantRepository tenantRepository;
    private final TenantMapper tenantMapper;
    private final TenantFiscalService tenantFiscalService;

    public UpdateTenantService(TenantRepository tenantRepository, TenantMapper tenantMapper) {
        this(tenantRepository, tenantMapper, null);
    }

    @Autowired
    public UpdateTenantService(
            TenantRepository tenantRepository,
            TenantMapper tenantMapper,
            @Autowired(required = false) TenantFiscalService tenantFiscalService
    ) {
        this.tenantRepository = tenantRepository;
        this.tenantMapper = tenantMapper;
        this.tenantFiscalService = tenantFiscalService;
    }

    @Override
    @Caching(evict = {
            @CacheEvict(value = "storefront_menu", allEntries = true),
            @CacheEvict(value = "storefront_categories", allEntries = true)
    })
    @Transactional
    public TenantResponse execute(UUID id, TenantUpdateRequest request) {
        Tenant tenant = tenantRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Restaurante no encontrado"));

        if (request.name() != null) tenant.setName(request.name());
        if (request.logoUrl() != null) tenant.setLogoUrl(request.logoUrl());
        if (request.bannerUrl() != null) tenant.setBannerUrl(request.bannerUrl());
        if (request.phone() != null) tenant.setPhone(request.phone());
        if (request.address() != null) tenant.setAddress(request.address());
        if (request.latitude() != null && request.longitude() != null) {
            tenant.setLocation(GeoUtils.createPoint(request.latitude(), request.longitude()));
        }
        if (request.deliveryRadiusKm() != null) tenant.setDeliveryRadiusKm(request.deliveryRadiusKm());
        if (request.defaultDeliveryFee() != null) tenant.setDefaultDeliveryFee(request.defaultDeliveryFee());
        if (Boolean.TRUE.equals(request.clearFreeDeliveryMinSubtotal())) {
            tenant.setFreeDeliveryMinSubtotal(null);
        } else if (request.freeDeliveryMinSubtotal() != null) {
            tenant.setFreeDeliveryMinSubtotal(request.freeDeliveryMinSubtotal());
        }
        if (Boolean.TRUE.equals(request.clearMaxDeliveryFee())) {
            tenant.setMaxDeliveryFee(null);
        } else if (request.maxDeliveryFee() != null) {
            tenant.setMaxDeliveryFee(request.maxDeliveryFee());
        }

        java.math.BigDecimal effectiveDefaultFee = tenant.getDefaultDeliveryFee() != null
                ? tenant.getDefaultDeliveryFee()
                : java.math.BigDecimal.ZERO;
        if (tenant.getMaxDeliveryFee() != null && tenant.getMaxDeliveryFee().compareTo(effectiveDefaultFee) < 0) {
            throw new BadRequestException(
                    "La tarifa máxima de envío no puede ser menor a la tarifa base de envío.");
        }
        if (request.isActive() != null) tenant.setIsActive(request.isActive());
        if (request.openingTime() != null) tenant.setOpeningTime(request.openingTime());
        if (request.closingTime() != null) tenant.setClosingTime(request.closingTime());
        if (request.deliveryEnabled() != null) tenant.setDeliveryEnabled(request.deliveryEnabled());
        if (request.takeawayEnabled() != null) tenant.setTakeawayEnabled(request.takeawayEnabled());
        if (request.dineInEnabled() != null) tenant.setDineInEnabled(request.dineInEnabled());
        if (tenantFiscalService != null) {
            tenantFiscalService.applyFiscalData(
                    tenant,
                    request.ruc(),
                    request.businessName(),
                    request.fiscalAddress(),
                    request.allowInvoice()
            );
        } else if (request.allowInvoice() != null) {
            tenant.setAllowInvoice(request.allowInvoice());
        }

        boolean deliveryEnabled = !Boolean.FALSE.equals(tenant.getDeliveryEnabled());
        boolean takeawayEnabled = !Boolean.FALSE.equals(tenant.getTakeawayEnabled());
        boolean dineInEnabled = !Boolean.FALSE.equals(tenant.getDineInEnabled());
        if (!deliveryEnabled && !takeawayEnabled && !dineInEnabled) {
            throw new BadRequestException(
                    "Debe habilitar al menos una modalidad de atención (delivery, para llevar o consumo en local).");
        }

        boolean hasSchedule = tenant.getOpeningTime() != null && tenant.getClosingTime() != null;
        LocalTime now = LocalTime.now();
        if (request.isOpen() != null) {
            tenant.setIsOpen(request.isOpen());
        } else if (hasSchedule) {
            tenant.syncOpenStatusWithSchedule(now);
        }

        Tenant updated = tenantRepository.save(tenant);
        log.info("Tenant actualizado: {}", updated.getId());
        return tenantMapper.toResponse(updated);
    }
}
