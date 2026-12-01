package lat.nexofood.api.modules.tracking.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import lat.nexofood.api.modules.tracking.web.dto.request.TrackingWebhookLocationRequest;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/webhooks/tracking")
@RequiredArgsConstructor
@Tag(name = "Tracking - Webhook", description = "Ingesta en tiempo real de coordenadas GPS vía webhook y difusión inmediata por SSE")
public class TrackingWebhookController {

    private final DeliveryTrackingService trackingService;

    @PostMapping("/location")
    @Operation(summary = "Webhook: recibir coordenadas GPS de repartidor (X-Tracking-Secret o Bearer JWT) y emitir SSE")
    public ResponseEntity<ApiResponse<DeliveryTrackingResponse>> ingestLocation(
            @RequestHeader(value = "X-Tracking-Secret", required = false) String trackingSecret,
            @Valid @RequestBody TrackingWebhookLocationRequest request
    ) {
        DeliveryTrackingResponse response = trackingService.updateDriverLocationFromWebhook(request, trackingSecret);
        return ResponseEntity.ok(
                ApiResponse.<DeliveryTrackingResponse>builder()
                        .success(true)
                        .message("Ubicación recibida y difundida exitosamente")
                        .data(response)
                        .build()
        );
    }
}
