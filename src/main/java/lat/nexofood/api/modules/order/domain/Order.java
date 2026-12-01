package lat.nexofood.api.modules.order.domain;

import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.JoinColumns;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lat.nexofood.api.common.model.BaseEntity;
import lat.nexofood.api.modules.identity.domain.CustomerAddress;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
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
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Entity
@Table(name = "orders")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class Order extends BaseEntity {

    @Id
    @GeneratedValue
    @UuidGenerator
    @EqualsAndHashCode.Include
    @Column(name = "id", updatable = false, nullable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "tenant_id", nullable = false)
    @ToString.Exclude
    private Tenant tenant;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumns({
            @JoinColumn(name = "tenant_id", referencedColumnName = "tenant_id", insertable = false, updatable = false, nullable = false),
            @JoinColumn(name = "customer_id", referencedColumnName = "user_id", insertable = false, updatable = false, nullable = false)
    })
    @ToString.Exclude
    private TenantCustomer customer;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "delivery_staff_id")
    @ToString.Exclude
    private User deliveryStaff;

    @Column(name = "order_number", length = 20, nullable = false)
    private String orderNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_type", length = 20)
    private BillingType billingType;

    @Column(name = "dni", length = 20)
    private String dni;

    @Column(name = "customer_billing_name", length = 255)
    private String customerBillingName;

    @Column(name = "ruc", length = 20)
    private String ruc;

    @Column(name = "business_name", length = 255)
    private String businessName;

    @Column(name = "fiscal_address", length = 255)
    private String fiscalAddress;

    @Column(name = "receipt_series", length = 4)
    private String receiptSeries;

    @Column(name = "receipt_correlative")
    private Integer receiptCorrelative;

    @Column(name = "receipt_number", length = 20)
    private String receiptNumber;

    @Column(name = "receipt_issued_at")
    private OffsetDateTime receiptIssuedAt;

    @Column(name = "issuer_ruc", length = 20)
    private String issuerRuc;

    @Column(name = "issuer_business_name", length = 255)
    private String issuerBusinessName;

    @Column(name = "issuer_fiscal_address", length = 255)
    private String issuerFiscalAddress;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_type", nullable = false, length = 50)
    @Builder.Default
    private DeliveryType deliveryType = DeliveryType.DELIVERY;

    @Column(name = "table_number", length = 30)
    private String tableNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    @Builder.Default
    private OrderStatus status = OrderStatus.PENDIENTE;

    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_status", length = 40)
    private DeliveryStatus deliveryStatus;

    @Column(name = "delivery_address", columnDefinition = "TEXT")
    private String deliveryAddress;

    @Column(name = "delivery_location", columnDefinition = "geometry(Point, 4326)")
    private Point deliveryLocation;

    @Column(name = "subtotal", precision = 10, scale = 2, nullable = false)
    private BigDecimal subtotal;

    @Column(name = "tax_total", precision = 10, scale = 2, nullable = false)
    @Builder.Default
    private BigDecimal taxTotal = new BigDecimal("0.00");

    @Column(name = "delivery_fee", precision = 10, scale = 2, nullable = false)
    @Builder.Default
    private BigDecimal deliveryFee = new BigDecimal("0.00");

    @Column(name = "total", precision = 10, scale = 2, insertable = false, updatable = false)
    private BigDecimal total;

    @Column(name = "notes", columnDefinition = "TEXT")
    private String notes;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @ToString.Exclude
    @Builder.Default
    private List<OrderItem> items = new ArrayList<>();

    /** Referencia opcional a la dirección guardada que originó este pedido. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "address_id")
    @ToString.Exclude
    private CustomerAddress address;

    @Column(name = "estimated_distance_km", precision = 6, scale = 2)
    private BigDecimal estimatedDistanceKm;

    @Column(name = "estimated_delivery_minutes")
    private Integer estimatedDeliveryMinutes;

    @Column(name = "estimated_arrival_at")
    private OffsetDateTime estimatedArrivalAt;

    @Column(name = "arrived_at_store_at")
    private OffsetDateTime arrivedAtStoreAt;

    @Column(name = "dispatched_at")
    private OffsetDateTime dispatchedAt;

    @Column(name = "delivered_at")
    private OffsetDateTime deliveredAt;

    @PrePersist
    @PreUpdate
    private void syncDerivedFields() {
        if (this.customerId == null && this.customer != null) {
            if (this.customer.getUser() != null && this.customer.getUser().getId() != null) {
                this.customerId = this.customer.getUser().getId();
            } else if (this.customer.getId() != null) {
                this.customerId = this.customer.getId().getUserId();
            }
        }
        if (this.deliveryType == DeliveryType.TAKEAWAY || this.deliveryType == DeliveryType.DINE_IN) {
            this.deliveryStatus = DeliveryStatus.NO_REPARTO;
        } else if (this.deliveryType == DeliveryType.DELIVERY && this.deliveryStatus == null) {
            if (this.status == OrderStatus.ENTREGADO) {
                this.deliveryStatus = DeliveryStatus.ENTREGADO;
            } else if (this.status == OrderStatus.EN_CAMINO) {
                this.deliveryStatus = DeliveryStatus.EN_CAMINO;
            } else if (this.status == OrderStatus.LISTO_PARA_ENTREGA) {
                this.deliveryStatus = DeliveryStatus.ESPERANDO_REPARTIDOR;
            } else {
                this.deliveryStatus = DeliveryStatus.PENDIENTE_ASIGNACION;
            }
        }
    }

    public void setCustomer(TenantCustomer customer) {
        this.customer = customer;
        if (customer != null) {
            if (customer.getUser() != null && customer.getUser().getId() != null) {
                this.customerId = customer.getUser().getId();
            } else if (customer.getId() != null) {
                this.customerId = customer.getId().getUserId();
            }
        }
    }
}
