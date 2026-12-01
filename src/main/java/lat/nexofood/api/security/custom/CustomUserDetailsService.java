package lat.nexofood.api.security.custom;

import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.common.constants.ErrorMessages;
import lat.nexofood.api.common.security.PasswordPolicyValidator;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.infrastructure.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

@Service
public class CustomUserDetailsService implements UserDetailsService {

    private final UserRepository userRepository;
    private final CacheManager cacheManager;

    public CustomUserDetailsService(UserRepository userRepository) {
        this(userRepository, null);
    }

    @Autowired
    public CustomUserDetailsService(
            UserRepository userRepository,
            @Autowired(required = false) CacheManager cacheManager
    ) {
        this.userRepository = userRepository;
        this.cacheManager = cacheManager;
    }

    @Override
    public UserDetails loadUserByUsername(String email) throws UsernameNotFoundException {
        String normalizedEmail = PasswordPolicyValidator.normalizeEmail(email);

        Cache cache = cacheManager != null ? cacheManager.getCache(CacheConfig.CACHE_AUTH_USER_DETAILS) : null;
        if (cache != null) {
            CustomUserDetails cached = cache.get(normalizedEmail, CustomUserDetails.class);
            if (cached != null) {
                return cached;
            }
        }

        User user = userRepository
                .findByEmail(normalizedEmail)
                .orElseThrow(() -> new UsernameNotFoundException(
                        ErrorMessages.USER_NOT_FOUND));

        if (user.getDeletedAt() != null) {
            throw new UsernameNotFoundException(ErrorMessages.USER_NOT_FOUND);
        }

        CustomUserDetails details = new CustomUserDetails(user);
        if (cache != null) {
            cache.put(normalizedEmail, details);
        }
        return details;
    }

    public UserDetails findByEmail(String email) throws UsernameNotFoundException {
        return loadUserByUsername(email);
    }
}
