package lat.nexofood.api.common.security;

import lat.nexofood.api.common.config.TenantConnectionPreparer;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Componente transaccional auxiliar para consultar el rol efectivo de un usuario en un tenant
 * respetando Row Level Security (RLS) cuando no existe entrada previa en caché.
 */
@Component
@RequiredArgsConstructor
public class TenantRoleLookupHelper {

    private final TenantRepository tenantRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final TenantConnectionPreparer tenantConnectionPreparer;

    @Transactional(readOnly = true)
    public Optional<TenantStaffRole> loadActiveRoleFromDb(UUID tenantId, UUID userId) {
        if (tenantId == null || userId == null) {
            return Optional.empty();
        }
        if (!tenantId.equals(TenantContext.getTenantId()) && tenantConnectionPreparer != null) {
            tenantConnectionPreparer.setTenantContext(tenantId);
        }
        boolean isOwner = tenantRepository.findById(tenantId)
                .map(tenant -> tenant.getOwner() != null && userId.equals(tenant.getOwner().getId()))
                .orElse(false);
        if (isOwner) {
            return Optional.of(TenantStaffRole.OWNER);
        }
        return tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId)
                .map(member -> member.getRole());
    }
}
