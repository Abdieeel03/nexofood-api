package lat.nexofood.api.modules.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lat.nexofood.api.common.model.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "tenant_receipt_counters")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class TenantReceiptCounter extends BaseEntity {

    @EmbeddedId
    @EqualsAndHashCode.Include
    private TenantReceiptCounterId id;

    @Column(name = "series", length = 4, nullable = false)
    private String series;

    @Column(name = "last_correlative", nullable = false)
    @Builder.Default
    private Integer lastCorrelative = 0;
}
