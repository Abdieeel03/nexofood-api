package lat.nexofood.api.modules.store.application.service.auth;

import lat.nexofood.api.common.audit.AuditAction;
import lat.nexofood.api.common.audit.SecurityAuditLogger;
import lat.nexofood.api.common.constants.ErrorMessages;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.exception.UnauthorizedException;
import lat.nexofood.api.common.security.PasswordPolicyValidator;
import lat.nexofood.api.common.security.TokenHashUtil;
import lat.nexofood.api.modules.identity.application.service.LoginService;
import lat.nexofood.api.modules.identity.domain.RefreshToken;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.infrastructure.repository.RefreshTokenRepository;
import lat.nexofood.api.modules.identity.infrastructure.repository.UserRepository;
import lat.nexofood.api.modules.identity.web.mapper.UserMapper;
import lat.nexofood.api.modules.store.application.usecase.auth.StoreLoginUseCase;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantCustomerId;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantCustomerRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.store.web.dto.request.StoreLoginRequest;
import lat.nexofood.api.modules.store.web.dto.response.StoreAuthResponse;
import lat.nexofood.api.modules.store.web.mapper.TenantCustomerMapper;
import lat.nexofood.api.security.jwt.JwtService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Slf4j
@Service
@RequiredArgsConstructor
public class StoreLoginService implements StoreLoginUseCase {

    private static final String DUMMY_PASSWORD_HASH =
            "$2a$10$7EqJtq98hPqEX7fNZaFWoOHi6M1R8vA/p7vM5D/t/5H6X2k1R.O6a";

    private final TenantRepository tenantRepository;
    private final UserRepository userRepository;
    private final TenantCustomerRepository tenantCustomerRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final UserMapper userMapper;
    private final TenantCustomerMapper tenantCustomerMapper;

    @Override
    @Transactional(noRollbackFor = UnauthorizedException.class)
    public StoreAuthResponse execute(String tenantSlug, StoreLoginRequest request) {
        String normalizedEmail = PasswordPolicyValidator.normalizeEmail(request.email());

        // 1. Validar credenciales contra User global
        User user = userRepository.findByEmail(normalizedEmail).orElse(null);
        if (user == null) {
            passwordEncoder.matches(request.password(), DUMMY_PASSWORD_HASH);
            throw new UnauthorizedException(ErrorMessages.INVALID_CREDENTIALS);
        }

        if (user.getDeletedAt() != null) {
            throw new UnauthorizedException(ErrorMessages.USER_INACTIVE);
        }

        if (user.isAccountLocked()) {
            throw new UnauthorizedException(ErrorMessages.ACCOUNT_LOCKED);
        }

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            boolean lockedNow = user.recordFailedLogin(LoginService.MAX_FAILED_ATTEMPTS, LoginService.LOCK_DURATION_MINUTES);
            userRepository.save(user);
            if (lockedNow) {
                new SecurityAuditLogger().logEventWithActor(
                        AuditAction.ACCOUNT_LOCKOUT,
                        normalizedEmail,
                        null,
                        user.getId() != null ? user.getId().toString() : normalizedEmail,
                        "Cuenta bloqueada temporalmente en tienda '" + tenantSlug + "' tras " + user.getFailedLoginAttempts() + " intentos fallidos"
                );
            }
            throw new UnauthorizedException(ErrorMessages.INVALID_CREDENTIALS);
        }

        if (!Boolean.TRUE.equals(user.getIsActive())) {
            throw new UnauthorizedException(ErrorMessages.USER_INACTIVE);
        }

        if ((user.getFailedLoginAttempts() != null && user.getFailedLoginAttempts() > 0)
                || user.getLockedUntil() != null) {
            user.resetFailedLoginAttempts();
            userRepository.save(user);
        }

        // 2. Validar que el tenant exista
        Tenant tenant = tenantRepository.findBySlug(tenantSlug)
                .orElseThrow(() -> new ResourceNotFoundException("Restaurante no encontrado: " + tenantSlug));

        // 3. Autoasociación: si no existe TenantCustomer para este tenant, crearlo
        TenantCustomer tenantCustomer = tenantCustomerRepository
                .findById(new TenantCustomerId(tenant.getId(), user.getId()))
                .orElseGet(() -> {
                    log.info("Autoasociando usuario {} al tenant '{}'", user.getId(), tenantSlug);
                    TenantCustomer newCustomer = TenantCustomer.builder()
                            .id(new TenantCustomerId(tenant.getId(), user.getId()))
                            .tenant(tenant)
                            .user(user)
                            .build();
                    return tenantCustomerRepository.save(newCustomer);
                });

        // 4. Verificación de bloqueo
        if (Boolean.TRUE.equals(tenantCustomer.getIsBlocked())) {
            throw new UnauthorizedException("Tu cuenta ha sido bloqueada por este comercio. " +
                    "Por favor contacta al restaurante para más información.");
        }

        // 5. Rotar refresh token y emitir tokens JWT
        refreshTokenRepository.revokeAllUserTokens(user.getEmail());

        String accessToken = jwtService.generateToken(user);
        String refreshTokenStr = jwtService.generateRefreshToken(user);
        RefreshToken refreshToken = RefreshToken.builder()
                .tokenHash(TokenHashUtil.hash(refreshTokenStr))
                .user(user)
                .expiryDate(LocalDateTime.now().plus(jwtService.getRefreshExpirationTime(), ChronoUnit.MILLIS))
                .revoked(false)
                .build();
        refreshTokenRepository.save(refreshToken);

        log.info("Login exitoso en tienda '{}' para userId: {}", tenantSlug, user.getId());

        return StoreAuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshTokenStr)
                .tokenType("Bearer")
                .expiresIn(jwtService.getExpirationTime() / 1000)
                .user(userMapper.toResponse(user))
                .customerProfile(tenantCustomerMapper.toResponse(tenantCustomer))
                .build();
    }
}
