package lat.nexofood.api.modules.store.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lat.nexofood.api.common.model.BaseEntity;
import lat.nexofood.api.common.security.SecurityCacheEntityListener;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.UuidGenerator;
import org.locationtech.jts.geom.Point;

import java.math.BigDecimal;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@EntityListeners(SecurityCacheEntityListener.class)
@Table(name = "tenants")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class Tenant extends BaseEntity {

    @Id
    @GeneratedValue
    @UuidGenerator
    @EqualsAndHashCode.Include
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "subscription_id", unique = true, nullable = false)
    @ToString.Exclude
    private Subscription subscription;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id", unique = true, nullable = false)
    @ToString.Exclude
    private User owner;

    @Column(name = "name", length = 150, nullable = false)
    private String name;

    @Column(name = "slug", unique = true, length = 100, nullable = false)
    private String slug;

    @Column(name = "ruc", length = 20)
    private String ruc;

    @Column(name = "business_name", length = 255)
    private String businessName;

    @Column(name = "fiscal_address", length = 255)
    private String fiscalAddress;

    @Column(name = "ruc_status", length = 30)
    private String rucStatus;

    @Column(name = "ruc_condition", length = 30)
    private String rucCondition;

    @Column(name = "allow_invoice", nullable = false)
    @Builder.Default
    private Boolean allowInvoice = true;

    @Column(name = "logo_url", columnDefinition = "TEXT")
    private String logoUrl;

    @Column(name = "banner_url", columnDefinition = "TEXT")
    private String bannerUrl;

    @Column(name = "phone", length = 20)
    private String phone;

    @Column(name = "address", columnDefinition = "TEXT")
    private String address;

    @Column(name = "location", columnDefinition = "geometry(Point, 4326)")
    private Point location;

    @Column(name = "delivery_radius_km", precision = 5, scale = 2)
    @Builder.Default
    private BigDecimal deliveryRadiusKm = new BigDecimal("5.00");

    @Column(name = "default_delivery_fee", precision = 10, scale = 2)
    @Builder.Default
    private BigDecimal defaultDeliveryFee = new BigDecimal("0.00");

    @Column(name = "free_delivery_min_subtotal", precision = 10, scale = 2)
    private BigDecimal freeDeliveryMinSubtotal;

    @Column(name = "max_delivery_fee", precision = 10, scale = 2)
    private BigDecimal maxDeliveryFee;

    @Column(name = "mp_access_token_enc", columnDefinition = "BYTEA")
    @Convert(converter = lat.nexofood.api.common.security.EncryptedStringConverter.class)
    @ToString.Exclude
    private String mpAccessToken;

    @Column(name = "mp_public_key_enc", columnDefinition = "BYTEA")
    @Convert(converter = lat.nexofood.api.common.security.EncryptedStringConverter.class)
    @ToString.Exclude
    private String mpPublicKey;

    @Column(name = "mp_refresh_token_enc", columnDefinition = "BYTEA")
    @Convert(converter = lat.nexofood.api.common.security.EncryptedStringConverter.class)
    @ToString.Exclude
    private String mpRefreshToken;

    @Column(name = "mp_user_id", length = 100)
    private String mpUserId;

    @Column(name = "mp_connected_at")
    private OffsetDateTime mpConnectedAt;

    @Column(name = "mp_token_expires_at")
    private OffsetDateTime mpTokenExpiresAt;

    @Column(name = "is_active", nullable = false)
    @Builder.Default
    private Boolean isActive = true;

    @Column(name = "opening_time")
    private LocalTime openingTime;

    @Column(name = "closing_time")
    private LocalTime closingTime;

    @Column(name = "is_open", nullable = false)
    @Builder.Default
    private Boolean isOpen = true;

    @Column(name = "delivery_enabled", nullable = false)
    @Builder.Default
    private Boolean deliveryEnabled = true;

    @Column(name = "takeaway_enabled", nullable = false)
    @Builder.Default
    private Boolean takeawayEnabled = true;

    @Column(name = "dine_in_enabled", nullable = false)
    @Builder.Default
    private Boolean dineInEnabled = true;

    public boolean isMercadoPagoConnected() {
        return mpAccessToken != null && !mpAccessToken.isBlank();
    }

    public boolean isBillingEnabled() {
        return ruc != null && !ruc.isBlank();
    }

    public boolean allowsInvoice() {
        return isBillingEnabled() && !Boolean.FALSE.equals(allowInvoice);
    }

    public boolean isSubscriptionExpiredOrInactive() {
        if (subscription == null) {
            return false;
        }
        SubscriptionStatus status = subscription.getStatus();
        boolean statusValid = status == SubscriptionStatus.TRIAL || status == SubscriptionStatus.ACTIVE;
        boolean notExpired = subscription.getEndDate() == null
                || !subscription.getEndDate().isBefore(OffsetDateTime.now());
        return !statusValid || !notExpired;
    }

    public boolean isEffectivelyActive() {
        return Boolean.TRUE.equals(isActive) && !isSubscriptionExpiredOrInactive();
    }

    public boolean isWithinOperatingHours(LocalTime currentTime) {
        if (!isEffectivelyActive()) {
            return false;
        }
        if (openingTime == null || closingTime == null || currentTime == null) {
            return !Boolean.FALSE.equals(isOpen);
        }
        if (openingTime.equals(closingTime)) {
            return true;
        }
        if (openingTime.isBefore(closingTime)) {
            return !currentTime.isBefore(openingTime) && currentTime.isBefore(closingTime);
        }
        return !currentTime.isBefore(openingTime) || currentTime.isBefore(closingTime);
    }

    public boolean syncOpenStatusWithSchedule(LocalTime currentTime) {
        boolean shouldBeOpen = isWithinOperatingHours(currentTime);
        if (!Boolean.valueOf(shouldBeOpen).equals(isOpen)) {
            this.isOpen = shouldBeOpen;
            return true;
        }
        return false;
    }
}
