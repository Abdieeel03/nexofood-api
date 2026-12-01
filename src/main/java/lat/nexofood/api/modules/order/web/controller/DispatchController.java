package lat.nexofood.api.modules.order.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.modules.order.application.service.DeliveryDispatchService;
import lat.nexofood.api.modules.order.web.dto.request.DispatchReassignRequest;
import lat.nexofood.api.modules.order.web.dto.response.DispatchOverviewResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/dispatch")
@RequiredArgsConstructor
@PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
@Tag(name = "Dispatch - Gestión Manual de Repartos", description = "Panel operativo para OWNER y ADMIN: repartidores, colas y reasignación")
public class DispatchController {

    private final DeliveryDispatchService deliveryDispatchService;

    @GetMapping("/overview")
    @Operation(summary = "Obtener resumen de repartidores disponibles, pedidos sin asignar y entregas activas")
    public ResponseEntity<ApiResponse<DispatchOverviewResponse>> getDispatchOverview(
            @PathVariable UUID tenantId
    ) {
        DispatchOverviewResponse response = deliveryDispatchService.getDispatchOverview(tenantId);
        return ResponseEntity.ok(
                ApiResponse.<DispatchOverviewResponse>builder()
                        .success(true)
                        .message("Resumen de despacho obtenido exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PostMapping("/orders/{orderId}/reassign")
    @Operation(summary = "Asignar, reasignar o liberar repartidor de un pedido DELIVERY")
    public ResponseEntity<ApiResponse<OrderResponse>> reassignOrderDriver(
            @PathVariable UUID tenantId,
            @PathVariable UUID orderId,
            @Valid @RequestBody(required = false) DispatchReassignRequest request
    ) {
        UUID driverUserId = request != null ? request.driverUserId() : null;
        OrderResponse response = deliveryDispatchService.reassignOrderDriver(tenantId, orderId, driverUserId);
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message(driverUserId == null
                                ? "Repartidor liberado del pedido exitosamente"
                                : "Repartidor reasignado exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PostMapping("/orders/{orderId}/auto-dispatch")
    @Operation(summary = "Ejecutar despacho automático o enviar solicitud al repartidor disponible más cercano")
    public ResponseEntity<ApiResponse<OrderResponse>> triggerAutoDispatch(
            @PathVariable UUID tenantId,
            @PathVariable UUID orderId
    ) {
        OrderResponse response = deliveryDispatchService.triggerAutoDispatch(tenantId, orderId);
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Despacho automático ejecutado exitosamente")
                        .data(response)
                        .build()
        );
    }
}
