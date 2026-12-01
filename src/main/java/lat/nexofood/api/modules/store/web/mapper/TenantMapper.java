package lat.nexofood.api.modules.store.web.mapper;

import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.web.dto.request.TenantCreateRequest;
import lat.nexofood.api.modules.store.web.dto.response.TenantResponse;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalTime;

@Component
public class TenantMapper {

    public TenantResponse toResponse(Tenant tenant) {
        if (tenant == null) {
            return null;
        }
        return TenantResponse.builder()
                .id(tenant.getId())
                .subscriptionId(tenant.getSubscription() != null ? tenant.getSubscription().getId() : null)
                .ownerId(tenant.getOwner() != null ? tenant.getOwner().getId() : null)
                .name(tenant.getName())
                .slug(tenant.getSlug())
                .ruc(tenant.getRuc())
                .businessName(tenant.getBusinessName())
                .fiscalAddress(tenant.getFiscalAddress())
                .rucStatus(tenant.getRucStatus())
                .rucCondition(tenant.getRucCondition())
                .allowInvoice(!Boolean.FALSE.equals(tenant.getAllowInvoice()))
                .billingEnabled(tenant.isBillingEnabled())
                .logoUrl(tenant.getLogoUrl())
                .bannerUrl(tenant.getBannerUrl())
                .phone(tenant.getPhone())
                .address(tenant.getAddress())
                .latitude(GeoUtils.getLatitude(tenant.getLocation()))
                .longitude(GeoUtils.getLongitude(tenant.getLocation()))
                .deliveryRadiusKm(tenant.getDeliveryRadiusKm())
                .defaultDeliveryFee(tenant.getDefaultDeliveryFee())
                .freeDeliveryMinSubtotal(tenant.getFreeDeliveryMinSubtotal())
                .maxDeliveryFee(tenant.getMaxDeliveryFee())
                .isMpConnected(tenant.isMercadoPagoConnected() || tenant.getMpConnectedAt() != null)
                .onlinePaymentsEnabled(tenant.isMercadoPagoConnected())
                .mpUserId(tenant.getMpUserId())
                .mpConnectedAt(tenant.getMpConnectedAt())
                .mpTokenExpiresAt(tenant.getMpTokenExpiresAt())
                .isActive(tenant.getIsActive())
                .openingTime(tenant.getOpeningTime())
                .closingTime(tenant.getClosingTime())
                .isOpen(resolveEffectiveIsOpen(tenant))
                .deliveryEnabled(!Boolean.FALSE.equals(tenant.getDeliveryEnabled()))
                .takeawayEnabled(!Boolean.FALSE.equals(tenant.getTakeawayEnabled()))
                .dineInEnabled(!Boolean.FALSE.equals(tenant.getDineInEnabled()))
                .createdAt(tenant.getCreatedAt())
                .updatedAt(tenant.getUpdatedAt())
                .build();
    }

    public boolean resolveEffectiveIsOpen(Tenant tenant) {
        if (tenant == null) {
            return false;
        }
        return tenant.isEffectivelyActive() && !Boolean.FALSE.equals(tenant.getIsOpen());
    }

    public Tenant toEntity(TenantCreateRequest request, Subscription subscription, User owner) {
        if (request == null) {
            return null;
        }
        Tenant tenant = Tenant.builder()
                .subscription(subscription)
                .owner(owner)
                .name(request.name())
                .slug(request.slug())
                .logoUrl(request.logoUrl())
                .bannerUrl(request.bannerUrl())
                .phone(request.phone())
                .address(request.address())
                .location(GeoUtils.createPoint(request.latitude(), request.longitude()))
                .deliveryRadiusKm(request.deliveryRadiusKm() != null ? request.deliveryRadiusKm() : new BigDecimal("5.00"))
                .defaultDeliveryFee(request.defaultDeliveryFee() != null ? request.defaultDeliveryFee() : BigDecimal.ZERO)
                .freeDeliveryMinSubtotal(request.freeDeliveryMinSubtotal())
                .maxDeliveryFee(request.maxDeliveryFee())
                .openingTime(request.openingTime())
                .closingTime(request.closingTime())
                .deliveryEnabled(request.deliveryEnabled() != null ? request.deliveryEnabled() : true)
                .takeawayEnabled(request.takeawayEnabled() != null ? request.takeawayEnabled() : true)
                .dineInEnabled(request.dineInEnabled() != null ? request.dineInEnabled() : true)
                .allowInvoice(request.allowInvoice() != null ? request.allowInvoice() : true)
                .build();
        tenant.syncOpenStatusWithSchedule(LocalTime.now());
        return tenant;
    }
}
