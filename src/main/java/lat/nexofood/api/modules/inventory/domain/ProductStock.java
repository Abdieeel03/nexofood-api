package lat.nexofood.api.modules.inventory.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.model.BaseEntity;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.store.domain.Tenant;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;
import org.hibernate.annotations.UuidGenerator;

import java.util.UUID;

@Entity
@Table(name = "product_stock")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@ToString
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class ProductStock extends BaseEntity {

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

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false, unique = true)
    @ToString.Exclude
    private Product product;

    @Column(name = "current_stock", nullable = false, columnDefinition = "INTEGER DEFAULT 0")
    @Builder.Default
    private Integer currentStock = 0;

    public void increaseStock(int quantity) {
        if (quantity <= 0) {
            throw new BadRequestException("La cantidad a incrementar en inventario debe ser mayor a cero.");
        }
        int base = this.currentStock != null ? this.currentStock : 0;
        this.currentStock = base + quantity;
    }

    public void decreaseStock(int quantity) {
        if (quantity <= 0) {
            throw new BadRequestException("La cantidad a descontar del inventario debe ser mayor a cero.");
        }
        int base = this.currentStock != null ? this.currentStock : 0;
        if (base < quantity) {
            String productName = this.product != null ? this.product.getName() : "producto";
            throw new BadRequestException(
                    "Stock insuficiente para el producto '" + productName + "'. Disponible: "
                            + base + ", solicitado: " + quantity + "."
            );
        }
        this.currentStock = base - quantity;
    }

    public void updateStock(int newStock) {
        if (newStock < 0) {
            throw new BadRequestException("El stock del producto no puede ser negativo.");
        }
        this.currentStock = newStock;
    }
}
