package lat.nexofood.api.modules.store.web.dto.response;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record TenantResponse(
        UUID id,
        UUID subscriptionId,
        UUID ownerId,
        String name,
        String slug,
        String ruc,
        String businessName,
        String fiscalAddress,
        String rucStatus,
        String rucCondition,
        Boolean allowInvoice,
        Boolean billingEnabled,
        String logoUrl,
        String bannerUrl,
        String phone,
        String address,
        Double latitude,
        Double longitude,
        BigDecimal deliveryRadiusKm,
        BigDecimal defaultDeliveryFee,
        BigDecimal freeDeliveryMinSubtotal,
        BigDecimal maxDeliveryFee,
        Boolean isMpConnected,
        Boolean onlinePaymentsEnabled,
        String mpUserId,
        OffsetDateTime mpConnectedAt,
        OffsetDateTime mpTokenExpiresAt,
        Boolean isActive,
        LocalTime openingTime,
        LocalTime closingTime,
        Boolean isOpen,
        Boolean deliveryEnabled,
        Boolean takeawayEnabled,
        Boolean dineInEnabled,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {}
