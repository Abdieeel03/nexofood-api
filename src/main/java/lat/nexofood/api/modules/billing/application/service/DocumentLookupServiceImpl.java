package lat.nexofood.api.modules.billing.application.service;

import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.modules.billing.domain.DocumentLookupCache;
import lat.nexofood.api.modules.billing.domain.DocumentLookupCacheId;
import lat.nexofood.api.modules.billing.infrastructure.client.DocumentLookupClient;
import lat.nexofood.api.modules.billing.infrastructure.client.DocumentLookupException;
import lat.nexofood.api.modules.billing.infrastructure.config.DocumentLookupProperties;
import lat.nexofood.api.modules.billing.infrastructure.repository.DocumentLookupCacheRepository;
import lat.nexofood.api.modules.billing.web.dto.DniLookupResponse;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class DocumentLookupServiceImpl implements DocumentLookupService {

    private static final String TYPE_RUC = "RUC";
    private static final String TYPE_DNI = "DNI";
    private static final int[] RUC_WEIGHTS = {5, 4, 3, 2, 7, 6, 5, 4, 3, 2};

    private final DocumentLookupClient lookupClient;
    private final DocumentLookupCacheRepository cacheRepository;
    private final DocumentLookupProperties properties;
    private final CacheManager cacheManager;

    @Override
    @Transactional
    public RucLookupResponse lookupRuc(String rawRuc) {
        String ruc = normalize(rawRuc);
        if (!isValidPeruRuc(ruc)) {
            throw new BadRequestException("El RUC debe tener 11 dígitos, empezar con 10 o 20 y tener un dígito verificador válido.");
        }

        String cacheKey = TYPE_RUC + ":" + ruc;
        RucLookupResponse inMemory = getFromMemoryCache(cacheKey, RucLookupResponse.class);
        if (inMemory != null) {
            return inMemory;
        }

        OffsetDateTime now = OffsetDateTime.now();
        Optional<DocumentLookupCache> dbCached = cacheRepository.findByIdAndExpiresAtAfter(
                new DocumentLookupCacheId(TYPE_RUC, ruc), now);
        if (dbCached.isPresent()) {
            RucLookupResponse response = mapRucFromCache(dbCached.get(), true);
            putInMemoryCache(cacheKey, response);
            return response;
        }

        try {
            DocumentLookupClient.RucLookupData fetched = lookupClient.fetchRuc(ruc)
                    .orElseThrow(() -> new ResourceNotFoundException("El RUC " + ruc + " no fue encontrado en SUNAT."));

            int ttlDays = Math.max(properties.getRucCacheDays(), 1);
            DocumentLookupCache saved = cacheRepository.save(DocumentLookupCache.builder()
                    .id(new DocumentLookupCacheId(TYPE_RUC, ruc))
                    .fullName(fetched.businessName())
                    .fiscalAddress(fetched.fiscalAddress())
                    .status(fetched.status())
                    .condition(fetched.condition())
                    .expiresAt(now.plusDays(ttlDays))
                    .build());

            RucLookupResponse response = mapRucFromCache(saved, false);
            putInMemoryCache(cacheKey, response);
            return response;
        } catch (DocumentLookupException ex) {
            if (!ex.isServiceUnavailable()) {
                throw ex;
            }
            log.warn("Fallback activado para consulta de RUC {}: {}", ruc, ex.getMessage());
            return RucLookupResponse.builder()
                    .ruc(ruc)
                    .activeAndHabido(true)
                    .unavailable(true)
                    .fromCache(false)
                    .message("No pudimos consultar SUNAT en este momento. Puedes ingresar los datos manualmente.")
                    .build();
        }
    }

    @Override
    @Transactional
    public DniLookupResponse lookupDni(String rawDni) {
        String dni = normalize(rawDni);
        if (dni == null || !dni.matches("^\\d{8}$")) {
            throw new BadRequestException("El DNI debe tener exactamente 8 dígitos numéricos.");
        }

        String cacheKey = TYPE_DNI + ":" + dni;
        DniLookupResponse inMemory = getFromMemoryCache(cacheKey, DniLookupResponse.class);
        if (inMemory != null) {
            return inMemory;
        }

        OffsetDateTime now = OffsetDateTime.now();
        Optional<DocumentLookupCache> dbCached = cacheRepository.findByIdAndExpiresAtAfter(
                new DocumentLookupCacheId(TYPE_DNI, dni), now);
        if (dbCached.isPresent()) {
            DniLookupResponse response = DniLookupResponse.builder()
                    .dni(dni)
                    .fullName(dbCached.get().getFullName())
                    .unavailable(false)
                    .fromCache(true)
                    .build();
            putInMemoryCache(cacheKey, response);
            return response;
        }

        try {
            DocumentLookupClient.DniLookupData fetched = lookupClient.fetchDni(dni)
                    .orElseThrow(() -> new ResourceNotFoundException("El DNI " + dni + " no fue encontrado en RENIEC."));

            int ttlDays = Math.max(properties.getDniCacheDays(), 1);
            cacheRepository.save(DocumentLookupCache.builder()
                    .id(new DocumentLookupCacheId(TYPE_DNI, dni))
                    .fullName(fetched.fullName())
                    .expiresAt(now.plusDays(ttlDays))
                    .build());

            DniLookupResponse response = DniLookupResponse.builder()
                    .dni(dni)
                    .fullName(fetched.fullName())
                    .unavailable(false)
                    .fromCache(false)
                    .build();
            putInMemoryCache(cacheKey, response);
            return response;
        } catch (DocumentLookupException ex) {
            if (!ex.isServiceUnavailable()) {
                throw ex;
            }
            log.warn("Fallback activado para consulta de DNI {}: {}", dni, ex.getMessage());
            return DniLookupResponse.builder()
                    .dni(dni)
                    .unavailable(true)
                    .fromCache(false)
                    .message("No pudimos consultar RENIEC en este momento. Puedes ingresar el nombre manualmente.")
                    .build();
        }
    }

    @Override
    public boolean isValidPeruRuc(String rawRuc) {
        String ruc = normalize(rawRuc);
        if (ruc == null || !ruc.matches("^(10|20)\\d{9}$")) {
            return false;
        }
        int sum = 0;
        for (int i = 0; i < 10; i++) {
            sum += (ruc.charAt(i) - '0') * RUC_WEIGHTS[i];
        }
        int remainder = 11 - (sum % 11);
        int expectedDigit = remainder == 10 ? 0 : (remainder == 11 ? 1 : remainder);
        int actualDigit = ruc.charAt(10) - '0';
        return actualDigit == expectedDigit;
    }

    private RucLookupResponse mapRucFromCache(DocumentLookupCache cache, boolean fromCache) {
        String status = cache.getStatus();
        String condition = cache.getCondition();
        boolean activeAndHabido = (status == null || "ACTIVO".equalsIgnoreCase(status))
                && (condition == null || "HABIDO".equalsIgnoreCase(condition));

        return RucLookupResponse.builder()
                .ruc(cache.getId().getDocumentNumber())
                .businessName(cache.getFullName())
                .fiscalAddress(cache.getFiscalAddress())
                .status(status)
                .condition(condition)
                .activeAndHabido(activeAndHabido)
                .unavailable(false)
                .fromCache(fromCache)
                .build();
    }

    private <T> T getFromMemoryCache(String key, Class<T> type) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_DOCUMENT_LOOKUP);
        return cache != null ? cache.get(key, type) : null;
    }

    private void putInMemoryCache(String key, Object value) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_DOCUMENT_LOOKUP);
        if (cache != null) {
            cache.put(key, value);
        }
    }

    private String normalize(String value) {
        return value == null ? null : value.trim();
    }
}
