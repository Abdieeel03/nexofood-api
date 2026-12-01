package lat.nexofood.api.modules.billing.application.service;

import lat.nexofood.api.common.config.CacheConfig;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.modules.billing.domain.DocumentLookupCache;
import lat.nexofood.api.modules.billing.domain.DocumentLookupCacheId;
import lat.nexofood.api.modules.billing.infrastructure.client.DocumentLookupClient;
import lat.nexofood.api.modules.billing.infrastructure.client.DocumentLookupException;
import lat.nexofood.api.modules.billing.infrastructure.config.DocumentLookupProperties;
import lat.nexofood.api.modules.billing.infrastructure.repository.DocumentLookupCacheRepository;
import lat.nexofood.api.modules.billing.web.dto.DniLookupResponse;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DocumentLookupServiceImplTest {

    @Mock
    private DocumentLookupClient lookupClient;

    @Mock
    private DocumentLookupCacheRepository cacheRepository;

    private DocumentLookupServiceImpl service;

    @BeforeEach
    void setUp() {
        DocumentLookupProperties properties = new DocumentLookupProperties();
        properties.setEnabled(true);
        properties.setRucCacheDays(7);
        properties.setDniCacheDays(30);
        service = new DocumentLookupServiceImpl(
                lookupClient,
                cacheRepository,
                properties,
                new ConcurrentMapCacheManager(CacheConfig.CACHE_DOCUMENT_LOOKUP)
        );
    }

    @Test
    @DisplayName("lookupRuc: consulta proveedor externo, guarda en caché y retorna datos oficiales")
    void lookupRucFetchesAndCaches() {
        String validRuc = "20100047218";
        when(cacheRepository.findByIdAndExpiresAtAfter(any(), any())).thenReturn(Optional.empty());
        when(lookupClient.fetchRuc(validRuc)).thenReturn(Optional.of(
                new DocumentLookupClient.RucLookupData(validRuc, "EMPRESA EJEMPLO S.A.C.", "AV. LIMA 123", "ACTIVO", "HABIDO")
        ));
        when(cacheRepository.save(any(DocumentLookupCache.class))).thenAnswer(inv -> inv.getArgument(0));

        RucLookupResponse first = service.lookupRuc(validRuc);
        RucLookupResponse second = service.lookupRuc(validRuc);

        assertFalse(first.unavailable());
        assertEquals("EMPRESA EJEMPLO S.A.C.", first.businessName());
        assertEquals("AV. LIMA 123", first.fiscalAddress());
        assertTrue(first.activeAndHabido());
        assertEquals("EMPRESA EJEMPLO S.A.C.", second.businessName());
        verify(lookupClient, times(1)).fetchRuc(validRuc);
    }

    @Test
    @DisplayName("lookupRuc: activa fallback cuando el servicio externo no responde")
    void lookupRucActivatesFallbackWhenServiceUnavailable() {
        String validRuc = "10460278975";
        when(cacheRepository.findByIdAndExpiresAtAfter(any(), any())).thenReturn(Optional.empty());
        when(lookupClient.fetchRuc(validRuc)).thenThrow(new DocumentLookupException("Timeout", true));

        RucLookupResponse response = service.lookupRuc(validRuc);

        assertTrue(response.unavailable());
        assertEquals(validRuc, response.ruc());
        assertNotNull(response.message());
    }

    @Test
    @DisplayName("lookupRuc: rechaza RUC que no empieza en 10 o 20 o con dígito verificador inválido")
    void lookupRucRejectsInvalidFormat() {
        assertThrows(BadRequestException.class, () -> service.lookupRuc("15123456789"));
        assertThrows(BadRequestException.class, () -> service.lookupRuc("20100047210"));
    }

    @Test
    @DisplayName("lookupDni: usa caché de base de datos cuando existe registro vigente")
    void lookupDniUsesDatabaseCache() {
        String dni = "44071488";
        DocumentLookupCache cached = DocumentLookupCache.builder()
                .id(new DocumentLookupCacheId("DNI", dni))
                .fullName("JUAN CARLOS PEREZ GOMEZ")
                .expiresAt(OffsetDateTime.now().plusDays(10))
                .build();
        when(cacheRepository.findByIdAndExpiresAtAfter(any(), any())).thenReturn(Optional.of(cached));

        DniLookupResponse response = service.lookupDni(dni);

        assertFalse(response.unavailable());
        assertTrue(response.fromCache());
        assertEquals("JUAN CARLOS PEREZ GOMEZ", response.fullName());
        verifyNoInteractions(lookupClient);
    }
}
