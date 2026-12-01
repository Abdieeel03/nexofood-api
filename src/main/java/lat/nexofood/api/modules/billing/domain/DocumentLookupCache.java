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

import java.time.OffsetDateTime;

@Entity
@Table(name = "document_lookup_cache")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@EqualsAndHashCode(onlyExplicitlyIncluded = true, callSuper = false)
public class DocumentLookupCache extends BaseEntity {

    @EmbeddedId
    @EqualsAndHashCode.Include
    private DocumentLookupCacheId id;

    @Column(name = "full_name", length = 255, nullable = false)
    private String fullName;

    @Column(name = "fiscal_address", length = 255)
    private String fiscalAddress;

    @Column(name = "status", length = 30)
    private String status;

    @Column(name = "condition", length = 30)
    private String condition;

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;
}
