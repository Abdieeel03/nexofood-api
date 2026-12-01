package lat.nexofood.api.modules.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;

@Embeddable
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@EqualsAndHashCode
public class DocumentLookupCacheId implements Serializable {

    @Column(name = "document_type", length = 10, nullable = false)
    private String documentType;

    @Column(name = "document_number", length = 15, nullable = false)
    private String documentNumber;
}
