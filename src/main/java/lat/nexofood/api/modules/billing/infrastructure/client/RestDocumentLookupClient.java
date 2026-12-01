package lat.nexofood.api.modules.billing.infrastructure.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lat.nexofood.api.modules.billing.domain.LookupProviderType;
import lat.nexofood.api.modules.billing.infrastructure.config.DocumentLookupProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Optional;

/**
 * Cliente HTTP para consulta de RUC (SUNAT) y DNI (RENIEC) usando Decolecta o APIsPERU.
 */
@Slf4j
@Component
public class RestDocumentLookupClient implements DocumentLookupClient {

    private final DocumentLookupProperties properties;
    private final ObjectMapper objectMapper;
    private final RestClient restClient;

    @Autowired
    public RestDocumentLookupClient(DocumentLookupProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        int timeoutMs = Math.max(properties.getTimeoutMs(), 1000);
        requestFactory.setConnectTimeout(timeoutMs);
        requestFactory.setReadTimeout(timeoutMs);
        this.restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public Optional<RucLookupData> fetchRuc(String ruc) {
        if (!properties.isEnabled()) {
            throw new DocumentLookupException("Consulta externa de documentos deshabilitada", true);
        }
        if (properties.getProvider() == LookupProviderType.MOCK) {
            return Optional.of(new RucLookupData(
                    ruc,
                    ruc.startsWith("10") ? "PERSONA NATURAL DEMO " + ruc : "EMPRESA DEMO " + ruc + " S.A.C.",
                    ruc.startsWith("10") ? null : "AV. DEMO 123, LIMA",
                    "ACTIVO",
                    "HABIDO"
            ));
        }

        String token = requireToken();
        JsonNode payload = executeLookupRequest(buildRucUrl(ruc), token, properties.getProvider());
        if (payload == null || payload.isMissingNode() || payload.isNull()) {
            return Optional.empty();
        }

        if (payload.has("success") && !payload.path("success").asBoolean(true)) {
            return Optional.empty();
        }

        JsonNode data = unwrapDataNode(payload);
        String businessName = firstNonBlank(data, "razon_social", "razonSocial", "nombre_o_razon_social", "name");
        if (businessName == null) {
            return Optional.empty();
        }

        String rawAddress = firstNonBlank(data, "direccion_completa", "direccion", "fiscalAddress", "domicilio_fiscal");
        String normalizedAddress = (rawAddress == null || rawAddress.equals("-") || rawAddress.equals("---"))
                ? null
                : rawAddress;
        String status = firstNonBlank(data, "estado", "status");
        String condition = firstNonBlank(data, "condicion", "condition");

        return Optional.of(new RucLookupData(ruc, businessName, normalizedAddress, status, condition));
    }

    @Override
    public Optional<DniLookupData> fetchDni(String dni) {
        if (!properties.isEnabled()) {
            throw new DocumentLookupException("Consulta externa de documentos deshabilitada", true);
        }
        if (properties.getProvider() == LookupProviderType.MOCK) {
            return Optional.of(new DniLookupData(dni, "CIUDADANO DEMO " + dni));
        }

        String token = requireToken();
        JsonNode payload = executeLookupRequest(buildDniUrl(dni), token, properties.getProvider());
        if (payload == null || payload.isMissingNode() || payload.isNull()) {
            return Optional.empty();
        }

        if (payload.has("success") && !payload.path("success").asBoolean(true)) {
            return Optional.empty();
        }

        JsonNode data = unwrapDataNode(payload);
        String explicitFullName = firstNonBlank(data, "full_name", "nombreCompleto", "nombre_completo");
        String firstNames = firstNonBlank(data, "nombres", "first_name", "firstName");
        String paternal = firstNonBlank(data, "apellido_paterno", "apellidoPaterno", "first_last_name");
        String maternal = firstNonBlank(data, "apellido_materno", "apellidoMaterno", "second_last_name");

        String combined = explicitFullName != null
                ? explicitFullName
                : joinParts(firstNames, paternal, maternal);

        if (combined == null) {
            return Optional.empty();
        }

        return Optional.of(new DniLookupData(dni, combined));
    }

    private String requireToken() {
        String token = properties.getToken();
        if (token == null || token.isBlank()) {
            throw new DocumentLookupException("Token de consulta RUC/DNI no configurado", true);
        }
        return token.trim();
    }

    private String buildRucUrl(String ruc) {
        if (properties.getProvider() == LookupProviderType.APISPERU) {
            return trimTrailingSlash(properties.getApisperuBaseUrl()) + "/api/v1/ruc/" + ruc + "?token=" + requireToken();
        }
        return trimTrailingSlash(properties.getDecolectaBaseUrl()) + "/v1/sunat/ruc?numero=" + ruc;
    }

    private String buildDniUrl(String dni) {
        if (properties.getProvider() == LookupProviderType.APISPERU) {
            return trimTrailingSlash(properties.getApisperuBaseUrl()) + "/api/v1/dni/" + dni + "?token=" + requireToken();
        }
        return trimTrailingSlash(properties.getDecolectaBaseUrl()) + "/v1/reniec/dni?numero=" + dni;
    }

    private JsonNode executeLookupRequest(String url, String token, LookupProviderType provider) {
        try {
            RestClient.RequestHeadersSpec<?> spec = restClient.get()
                    .uri(url)
                    .accept(MediaType.APPLICATION_JSON);

            if (provider == LookupProviderType.DECOLECTA) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            }

            String rawBody = spec.retrieve().body(String.class);
            if (rawBody == null || rawBody.isBlank()) {
                return null;
            }
            return objectMapper.readTree(rawBody);
        } catch (RestClientResponseException ex) {
            int code = ex.getStatusCode().value();
            if (code == 404 || code == 422) {
                return null;
            }
            log.warn("Error HTTP {} al consultar proveedor {}: {}", code, provider, ex.getResponseBodyAsString());
            throw new DocumentLookupException("El servicio de consulta RUC/DNI no respondió correctamente (HTTP " + code + ")", true, ex);
        } catch (RestClientException ex) {
            log.warn("Error de red/timeout al consultar proveedor {}: {}", provider, ex.getMessage());
            throw new DocumentLookupException("No se pudo conectar con el servicio de consulta RUC/DNI", true, ex);
        } catch (Exception ex) {
            log.warn("Error procesando respuesta del proveedor {}: {}", provider, ex.getMessage());
            throw new DocumentLookupException("Respuesta inválida del servicio de consulta RUC/DNI", true, ex);
        }
    }

    private JsonNode unwrapDataNode(JsonNode root) {
        JsonNode dataNode = root.path("data");
        return dataNode.isObject() ? dataNode : root;
    }

    private String firstNonBlank(JsonNode node, String... fieldNames) {
        for (String field : fieldNames) {
            JsonNode val = node.path(field);
            if (!val.isMissingNode() && !val.isNull()) {
                String text = val.asText("").trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return null;
    }

    private String joinParts(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                if (!sb.isEmpty()) {
                    sb.append(' ');
                }
                sb.append(part.trim());
            }
        }
        return sb.isEmpty() ? null : sb.toString();
    }

    private String trimTrailingSlash(String url) {
        if (url == null) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
