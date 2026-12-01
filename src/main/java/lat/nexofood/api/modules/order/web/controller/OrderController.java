package lat.nexofood.api.modules.order.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.modules.order.application.service.OrderService;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.web.dto.request.OrderAssignStaffRequest;
import lat.nexofood.api.modules.order.web.dto.request.OrderStatusUpdateRequest;
import lat.nexofood.api.modules.order.web.dto.request.TableOrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/orders")
@RequiredArgsConstructor
@Tag(name = "Order - Backoffice, KDS & Delivery", description = "Gestión administrativa, cocina (KDS) y reparto de órdenes del restaurante")
public class OrderController {

    private final OrderService orderService;

    @GetMapping
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).MESERO)")
    @Operation(summary = "Listar órdenes paginadas del restaurante con filtros opcionales (estado, modalidad, fechas, búsqueda)")
    public ResponseEntity<ApiResponse<PageResponse<OrderResponse>>> getOrders(
            @PathVariable UUID tenantId,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) DeliveryType deliveryType,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime fromDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime toDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) OffsetDateTime deliveredFrom,
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        PageResponse<OrderResponse> response = orderService.findByTenantPaginated(
                tenantId,
                status,
                deliveryType,
                fromDate,
                toDate,
                deliveredFrom,
                search,
                pageable
        );
        return ResponseEntity.ok(
                ApiResponse.<PageResponse<OrderResponse>>builder()
                        .success(true)
                        .message("Órdenes del restaurante obtenidas exitosamente")
                        .data(response)
                        .build()
        );
    }

    @GetMapping("/kds")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Cola KDS backoffice: obtener órdenes EN_PREPARACION ordenadas por antigüedad (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<List<OrderResponse>>> getKitchenOrders(@PathVariable UUID tenantId) {
        List<OrderResponse> response = orderService.getKitchenOrders(tenantId);
        return ResponseEntity.ok(
                ApiResponse.<List<OrderResponse>>builder()
                        .success(true)
                        .message("Cola de cocina (KDS) obtenida exitosamente")
                        .data(response)
                        .build()
        );
    }

    @GetMapping("/my-deliveries")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Backoffice reparto: obtener órdenes asignadas (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<List<OrderResponse>>> getMyAssignedDeliveries(
            @PathVariable UUID tenantId,
            @RequestParam(required = false) OrderStatus status
    ) {
        List<OrderResponse> response = orderService.getMyAssignedDeliveries(tenantId, status);
        return ResponseEntity.ok(
                ApiResponse.<List<OrderResponse>>builder()
                        .success(true)
                        .message("Órdenes asignadas de reparto obtenidas exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PostMapping("/table")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).MESERO)")
    @Operation(summary = "Registrar un nuevo pedido para mesa en salón (DINE_IN) (OWNER, ADMIN o MESERO)")
    public ResponseEntity<ApiResponse<OrderResponse>> createTableOrder(
            @PathVariable UUID tenantId,
            @Valid @RequestBody TableOrderCreateRequest request
    ) {
        OrderResponse response = orderService.createTableOrder(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Pedido en mesa registrado exitosamente")
                        .data(response)
                        .build()
        );
    }

    @GetMapping("/{id}")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).MESERO)")
    @Operation(summary = "Obtener detalle de una orden del restaurante por ID (OWNER, ADMIN o MESERO para no-delivery)")
    public ResponseEntity<ApiResponse<OrderResponse>> getOrderById(
            @PathVariable UUID tenantId,
            @PathVariable UUID id
    ) {
        OrderResponse response = orderService.findByIdAndTenant(id, tenantId);
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Orden obtenida exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PatchMapping("/{id}/status")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).MESERO)")
    @Operation(summary = "Cambiar estado de la orden desde backoffice (OWNER, ADMIN o MESERO solo LISTO_PARA_ENTREGA → ENTREGADO)")
    public ResponseEntity<ApiResponse<OrderResponse>> updateOrderStatus(
            @PathVariable UUID tenantId,
            @PathVariable UUID id,
            @Valid @RequestBody OrderStatusUpdateRequest request
    ) {
        OrderResponse response = orderService.updateStatus(tenantId, id, request.status());
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Estado de la orden actualizado exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PostMapping("/{id}/release")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Liberar manualmente una orden PENDIENTE sin pago aprobado y devolver su stock (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<OrderResponse>> releasePendingOrder(
            @PathVariable UUID tenantId,
            @PathVariable UUID id
    ) {
        OrderResponse response = orderService.releasePendingOrder(tenantId, id);
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Orden pendiente liberada y stock restaurado exitosamente")
                        .data(response)
                        .build()
        );
    }

    @PatchMapping("/{id}/assign")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Asignar un repartidor activo del restaurante a una orden DELIVERY")
    public ResponseEntity<ApiResponse<OrderResponse>> assignDeliveryStaff(
            @PathVariable UUID tenantId,
            @PathVariable UUID id,
            @Valid @RequestBody OrderAssignStaffRequest request
    ) {
        OrderResponse response = orderService.assignDeliveryStaff(tenantId, id, request.deliveryStaffId());
        return ResponseEntity.ok(
                ApiResponse.<OrderResponse>builder()
                        .success(true)
                        .message("Repartidor asignado exitosamente a la orden")
                        .data(response)
                        .build()
        );
    }
}
