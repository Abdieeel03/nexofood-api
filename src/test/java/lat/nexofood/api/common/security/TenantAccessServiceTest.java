package lat.nexofood.api.common.security;

import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.domain.UserSystemRole;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.CacheManager;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TenantAccessServiceTest {

    @Mock
    private CurrentUserProvider currentUserProvider;

    @Mock
    private TenantMemberRepository tenantMemberRepository;

    @Mock
    private TenantRepository tenantRepository;

    @InjectMocks
    private TenantAccessService tenantAccessService;

    @Test
    @DisplayName("SUPERADMIN no tiene acceso de backoffice de tenant si no es owner ni miembro")
    void superAdminDoesNotHaveTenantBackofficeAccess() {
        UUID tenantId = UUID.randomUUID();
        User superAdmin = User.builder()
                .id(UUID.randomUUID())
                .email("admin@nexofood.lat")
                .systemRole(UserSystemRole.SUPERADMIN)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(superAdmin);

        assertFalse(tenantAccessService.isMember(tenantId));
        assertFalse(tenantAccessService.isOwner(tenantId));
        assertFalse(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.ADMIN));
    }

    @Test
    @DisplayName("isOwner retorna true cuando el usuario es owner directo o miembro con rol OWNER")
    void isOwnerReturnsTrueForOwner() {
        UUID tenantId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        User owner = User.builder()
                .id(ownerId)
                .email("owner@nexofood.lat")
                .systemRole(UserSystemRole.USER)
                .build();
        Tenant tenant = Tenant.builder().id(tenantId).owner(owner).build();

        when(currentUserProvider.getCurrentUser()).thenReturn(owner);
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));

        assertTrue(tenantAccessService.isOwner(tenantId));
        assertTrue(tenantAccessService.isMember(tenantId));
    }

    @Test
    @DisplayName("isOwner retorna false para empleado que no es OWNER")
    void isOwnerReturnsFalseForRegularStaff() {
        UUID tenantId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();
        User staff = User.builder()
                .id(staffId)
                .email("cocinero@nexofood.lat")
                .systemRole(UserSystemRole.USER)
                .build();
        Tenant tenant = Tenant.builder()
                .id(tenantId)
                .owner(User.builder().id(UUID.randomUUID()).build())
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(staff);
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(tenantMemberRepository.existsByTenantIdAndUserIdAndIsActiveTrueAndRoleIn(
                eq(tenantId), eq(staffId), any()
        )).thenReturn(false);

        assertFalse(tenantAccessService.isOwner(tenantId));
    }

    @Test
    @DisplayName("hasAnyRole valida correctamente roles de TenantMember activo")
    void hasAnyRoleChecksActiveMembership() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        User user = User.builder()
                .id(userId)
                .email("admin-tienda@nexofood.lat")
                .systemRole(UserSystemRole.USER)
                .build();

        when(currentUserProvider.getCurrentUser()).thenReturn(user);
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.empty());
        when(tenantMemberRepository.existsByTenantIdAndUserIdAndIsActiveTrueAndRoleIn(
                eq(tenantId),
                eq(userId),
                eq(List.of(TenantStaffRole.OWNER, TenantStaffRole.ADMIN))
        )).thenReturn(true);

        assertTrue(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN));
    }

    @Test
    @DisplayName("Debe reutilizar el caché Caffeine de rol por tenant:user sin repetir consultas a base de datos")
    void shouldCacheTenantRoleAcrossMultipleChecks() {
        UUID tenantId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        TenantRoleLookupHelper lookupHelper = mock(TenantRoleLookupHelper.class);
        CacheManager cacheManager = new CacheConfig().cacheManager();
        when(currentUserProvider.getCurrentUserId()).thenReturn(userId);
        when(lookupHelper.loadActiveRoleFromDb(tenantId, userId)).thenReturn(Optional.of(TenantStaffRole.ADMIN));

        TenantAccessService cachedService = new TenantAccessService(
                currentUserProvider,
                tenantMemberRepository,
                tenantRepository,
                lookupHelper,
                cacheManager
        );

        assertTrue(cachedService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN));
        assertTrue(cachedService.isMember(tenantId));
        assertFalse(cachedService.isOwner(tenantId));
        assertEquals(Optional.of(TenantStaffRole.ADMIN), cachedService.getCurrentUserRoleInTenant(tenantId));

        // Las 4 comprobaciones se resuelven con 1 sola consulta a base de datos
        verify(lookupHelper, times(1)).loadActiveRoleFromDb(tenantId, userId);

        // Al invalidar la clave en caché, vuelve a consultar cambios de rol inmediatamente
        cacheManager.getCache(CacheConfig.CACHE_TENANT_ACCESS_ROLE).evict(tenantId + ":" + userId);
        when(lookupHelper.loadActiveRoleFromDb(tenantId, userId)).thenReturn(Optional.empty());
        assertFalse(cachedService.isMember(tenantId));
        verify(lookupHelper, times(2)).loadActiveRoleFromDb(tenantId, userId);
    }
}
