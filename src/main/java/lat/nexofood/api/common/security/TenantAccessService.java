package lat.nexofood.api.common.security;

import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

@Service("tenantAccess")
public class TenantAccessService {

    private static final String NO_ROLE_SENTINEL = "NONE";

    private final CurrentUserProvider currentUserProvider;
    private final TenantMemberRepository tenantMemberRepository;
    private final TenantRepository tenantRepository;
    private final TenantRoleLookupHelper roleLookupHelper;
    private final CacheManager cacheManager;

    public TenantAccessService(
            CurrentUserProvider currentUserProvider,
            TenantMemberRepository tenantMemberRepository,
            TenantRepository tenantRepository
    ) {
        this(currentUserProvider, tenantMemberRepository, tenantRepository, null, null);
    }

    @Autowired
    public TenantAccessService(
            CurrentUserProvider currentUserProvider,
            TenantMemberRepository tenantMemberRepository,
            TenantRepository tenantRepository,
            @Autowired(required = false) TenantRoleLookupHelper roleLookupHelper,
            @Autowired(required = false) CacheManager cacheManager
    ) {
        this.currentUserProvider = currentUserProvider;
        this.tenantMemberRepository = tenantMemberRepository;
        this.tenantRepository = tenantRepository;
        this.roleLookupHelper = roleLookupHelper;
        this.cacheManager = cacheManager;
    }

    public boolean isSuperAdmin() {
        return currentUserProvider.isSuperAdmin();
    }

    public boolean isMember(UUID tenantId) {
        if (tenantId == null) {
            return false;
        }
        try {
            UUID userId = resolveCurrentUserId();
            if (userId == null) {
                return false;
            }
            if (roleLookupHelper != null) {
                return resolveCachedOrLoadRole(tenantId, userId).isPresent();
            }
            return isDirectOwner(tenantId, userId)
                    || tenantMemberRepository.existsByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean isOwner(UUID tenantId) {
        if (tenantId == null) {
            return false;
        }
        try {
            UUID userId = resolveCurrentUserId();
            if (userId == null) {
                return false;
            }
            if (roleLookupHelper != null) {
                return resolveCachedOrLoadRole(tenantId, userId)
                        .map(role -> role == TenantStaffRole.OWNER)
                        .orElse(false);
            }
            return isDirectOwner(tenantId, userId)
                    || tenantMemberRepository.existsByTenantIdAndUserIdAndIsActiveTrueAndRoleIn(
                    tenantId, userId, Arrays.asList(TenantStaffRole.OWNER)
            );
        } catch (Exception e) {
            return false;
        }
    }

    public boolean hasAnyRole(UUID tenantId, TenantStaffRole... roles) {
        if (tenantId == null || roles == null || roles.length == 0) {
            return false;
        }
        try {
            UUID userId = resolveCurrentUserId();
            if (userId == null) {
                return false;
            }
            if (roleLookupHelper != null) {
                return resolveCachedOrLoadRole(tenantId, userId)
                        .map(role -> Arrays.asList(roles).contains(role))
                        .orElse(false);
            }
            boolean ownerIncluded = Arrays.asList(roles).contains(TenantStaffRole.OWNER);
            if (ownerIncluded && isDirectOwner(tenantId, userId)) {
                return true;
            }
            return tenantMemberRepository.existsByTenantIdAndUserIdAndIsActiveTrueAndRoleIn(
                    tenantId, userId, Arrays.asList(roles)
            );
        } catch (Exception e) {
            return false;
        }
    }

    public Optional<TenantStaffRole> getCurrentUserRoleInTenant(UUID tenantId) {
        UUID userId = resolveCurrentUserId();
        if (userId == null) {
            return Optional.empty();
        }
        if (roleLookupHelper != null) {
            return resolveCachedOrLoadRole(tenantId, userId);
        }
        if (isDirectOwner(tenantId, userId)) {
            return Optional.of(TenantStaffRole.OWNER);
        }
        return tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId)
                .map(member -> member.getRole());
    }

    private UUID resolveCurrentUserId() {
        UUID userId = currentUserProvider.getCurrentUserId();
        if (userId != null) {
            return userId;
        }
        User user = currentUserProvider.getCurrentUser();
        return user != null ? user.getId() : null;
    }

    private Optional<TenantStaffRole> resolveCachedOrLoadRole(UUID tenantId, UUID userId) {
        String cacheKey = tenantId + ":" + userId;
        Cache cache = cacheManager != null ? cacheManager.getCache(CacheConfig.CACHE_TENANT_ACCESS_ROLE) : null;
        if (cache != null) {
            String cached = cache.get(cacheKey, String.class);
            if (cached != null) {
                if (NO_ROLE_SENTINEL.equals(cached)) {
                    return Optional.empty();
                }
                try {
                    return Optional.of(TenantStaffRole.valueOf(cached));
                } catch (IllegalArgumentException ignored) {
                    cache.evict(cacheKey);
                }
            }
        }

        Optional<TenantStaffRole> loaded = roleLookupHelper.loadActiveRoleFromDb(tenantId, userId);
        if (cache != null) {
            cache.put(cacheKey, loaded.map(Enum::name).orElse(NO_ROLE_SENTINEL));
        }
        return loaded;
    }

    private boolean isDirectOwner(UUID tenantId, UUID userId) {
        return tenantRepository.findById(tenantId)
                .map(tenant -> tenant.getOwner() != null && userId.equals(tenant.getOwner().getId()))
                .orElse(false);
    }
}
