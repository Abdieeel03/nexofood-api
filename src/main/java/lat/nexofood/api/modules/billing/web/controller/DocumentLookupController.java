package lat.nexofood.api.modules.billing.web.controller;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.billing.application.service.DocumentLookupService;
import lat.nexofood.api.modules.billing.web.dto.DniLookupResponse;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/v1/lookup")
@RequiredArgsConstructor
@Tag(name = "Billing - Document Lookup", description = "Consultas de RUC (SUNAT) y DNI (RENIEC) para autocompletado")
public class DocumentLookupController {

    private final DocumentLookupService lookupService;
    private final CurrentUserProvider currentUserProvider;
    private final Map<String, Bucket> userBuckets = new ConcurrentHashMap<>();

    @GetMapping("/ruc/{ruc}")
    @Operation(summary = "Consultar datos fiscales de un RUC 10 o 20 en SUNAT (con caché y fallback)")
    public ResponseEntity<ApiResponse<RucLookupResponse>> lookupRuc(@PathVariable String ruc) {
        if (!tryConsumeRateLimitToken()) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(
                    ApiResponse.<RucLookupResponse>builder()
                            .success(false)
                            .message("Has realizado demasiadas consultas. Intenta nuevamente en unos segundos.")
                            .build()
            );
        }
        RucLookupResponse response = lookupService.lookupRuc(ruc);
        return ResponseEntity.ok(
                ApiResponse.<RucLookupResponse>builder()
                        .success(true)
                        .message(response.unavailable()
                                ? response.message()
                                : "RUC consultado exitosamente")
                        .data(response)
                        .build()
        );
    }

    @GetMapping("/dni/{dni}")
    @Operation(summary = "Consultar nombres completos de un DNI en RENIEC (con caché y fallback)")
    public ResponseEntity<ApiResponse<DniLookupResponse>> lookupDni(@PathVariable String dni) {
        if (!tryConsumeRateLimitToken()) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(
                    ApiResponse.<DniLookupResponse>builder()
                            .success(false)
                            .message("Has realizado demasiadas consultas. Intenta nuevamente en unos segundos.")
                            .build()
            );
        }
        DniLookupResponse response = lookupService.lookupDni(dni);
        return ResponseEntity.ok(
                ApiResponse.<DniLookupResponse>builder()
                        .success(true)
                        .message(response.unavailable()
                                ? response.message()
                                : "DNI consultado exitosamente")
                        .data(response)
                        .build()
        );
    }

    private boolean tryConsumeRateLimitToken() {
        String key = currentUserProvider.getCurrentUserId().toString();
        Bucket bucket = userBuckets.computeIfAbsent(key, ignored ->
                Bucket.builder()
                        .addLimit(Bandwidth.builder()
                                .capacity(30)
                                .refillGreedy(30, Duration.ofMinutes(1))
                                .build())
                        .build()
        );
        return bucket.tryConsume(1);
    }
}
