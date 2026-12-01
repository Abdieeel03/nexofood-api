package lat.nexofood.api.modules.billing.infrastructure.repository;

import lat.nexofood.api.modules.billing.domain.DocumentLookupCache;
import lat.nexofood.api.modules.billing.domain.DocumentLookupCacheId;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.Optional;

public interface DocumentLookupCacheRepository extends JpaRepository<DocumentLookupCache, DocumentLookupCacheId> {

    Optional<DocumentLookupCache> findByIdAndExpiresAtAfter(DocumentLookupCacheId id, OffsetDateTime now);
}
