package lat.nexofood.api.common.security;

import jakarta.persistence.PostPersist;
import jakarta.persistence.PostRemove;
import jakarta.persistence.PostUpdate;
import lat.nexofood.api.common.config.ApplicationContextProvider;
import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantMember;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

import java.util.UUID;

/**
 * Listener JPA que invalida inmediatamente las entradas en los cachés de seguridad y contexto
 * cuando cambia una entidad {@link User}, {@link TenantMember} o {@link Tenant}.
 */
public class SecurityCacheEntityListener {

    @PostPersist
    @PostUpdate
    @PostRemove
    public void onEntityChanged(Object entity) {
        if (entity == null) {
            return;
        }
        CacheManager cacheManager = ApplicationContextProvider.getBeanIfAvailable(CacheManager.class);
        if (cacheManager == null) {
            return;
        }

        if (entity instanceof User user) {
            evictUserDetails(cacheManager, user);
        } else if (entity instanceof TenantMember member) {
            evictTenantMemberRole(cacheManager, member);
        } else if (entity instanceof Tenant tenant) {
            evictTenantCaches(cacheManager, tenant);
        }
    }

    private void evictUserDetails(CacheManager cacheManager, User user) {
        Cache authCache = cacheManager.getCache(CacheConfig.CACHE_AUTH_USER_DETAILS);
        if (authCache == null) {
            return;
        }
        if (user.getEmail() != null && !user.getEmail().isBlank()) {
            authCache.evict(PasswordPolicyValidator.normalizeEmail(user.getEmail()));
        } else {
            authCache.clear();
        }
    }

    private void evictTenantMemberRole(CacheManager cacheManager, TenantMember member) {
        Cache roleCache = cacheManager.getCache(CacheConfig.CACHE_TENANT_ACCESS_ROLE);
        if (roleCache == null) {
            return;
        }
        try {
            UUID tenantId = member.getTenant() != null ? member.getTenant().getId() : null;
            UUID userId = member.getUser() != null ? member.getUser().getId() : null;
            if (tenantId != null && userId != null) {
                roleCache.evict(tenantId + ":" + userId);
                return;
            }
        } catch (Exception ignored) {
        }
        roleCache.clear();
    }

    private void evictTenantCaches(CacheManager cacheManager, Tenant tenant) {
        Cache slugCache = cacheManager.getCache(CacheConfig.CACHE_TENANT_ID_BY_SLUG);
        if (slugCache != null) {
            if (tenant.getSlug() != null && !tenant.getSlug().isBlank()) {
                slugCache.evict(tenant.getSlug());
            } else {
                slugCache.clear();
            }
        }

        Cache roleCache = cacheManager.getCache(CacheConfig.CACHE_TENANT_ACCESS_ROLE);
        if (roleCache != null) {
            try {
                UUID tenantId = tenant.getId();
                UUID ownerId = tenant.getOwner() != null ? tenant.getOwner().getId() : null;
                if (tenantId != null && ownerId != null) {
                    roleCache.evict(tenantId + ":" + ownerId);
                    return;
                }
            } catch (Exception ignored) {
            }
            roleCache.clear();
        }
    }
}
