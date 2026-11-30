package lat.nexofood.api.modules.inventory.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.modules.inventory.application.service.InventoryService;
import lat.nexofood.api.modules.inventory.web.dto.request.ProductStockEntryRequest;
import lat.nexofood.api.modules.inventory.web.dto.response.BulkReleaseReservationsResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.InventoryItemStatusResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.ProductStockEntryResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.StockReservationResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/inventory")
@RequiredArgsConstructor
@Tag(name = "Inventory", description = "Gestión de inventario de productos e ingresos de stock con costo unitario")
public class InventoryController {

    private final InventoryService inventoryService;

    @GetMapping
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Listar estado actual de inventario de los productos del restaurante (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<PageResponse<InventoryItemStatusResponse>>> getInventory(
            @PathVariable UUID tenantId,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) Boolean availableOnly,
            @PageableDefault(size = 20) Pageable pageable
    ) {
        PageResponse<InventoryItemStatusResponse> page = inventoryService.getInventoryStatus(
                tenantId,
                categoryId,
                search,
                availableOnly,
                pageable
        );
        return ResponseEntity.ok(
                ApiResponse.<PageResponse<InventoryItemStatusResponse>>builder()
                        .success(true)
                        .message("Inventario de productos obtenido exitosamente")
                        .data(page)
                        .build()
        );
    }

    @PostMapping("/entries")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Registrar un nuevo ingreso de stock con costo unitario para un producto (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<ProductStockEntryResponse>> registerStockEntry(
            @PathVariable UUID tenantId,
            @Valid @RequestBody ProductStockEntryRequest request
    ) {
        ProductStockEntryResponse entry = inventoryService.registerStockEntry(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(
                ApiResponse.<ProductStockEntryResponse>builder()
                        .success(true)
                        .message("Ingreso de stock registrado exitosamente")
                        .data(entry)
                        .build()
        );
    }

    @GetMapping("/entries")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Listar historial paginado de ingresos de stock y costos (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<PageResponse<ProductStockEntryResponse>>> getStockEntries(
            @PathVariable UUID tenantId,
            @RequestParam(required = false) UUID productId,
            @RequestParam(required = false) String fromDate,
            @RequestParam(required = false) String toDate,
            @PageableDefault(size = 20, sort = "createdAt", direction = Sort.Direction.DESC) Pageable pageable
    ) {
        LocalDate parsedFrom = parseOptionalDate(fromDate, "fromDate");
        LocalDate parsedTo = parseOptionalDate(toDate, "toDate");

        PageResponse<ProductStockEntryResponse> page = inventoryService.getStockEntries(
                tenantId,
                productId,
                parsedFrom,
                parsedTo,
                pageable
        );
        return ResponseEntity.ok(
                ApiResponse.<PageResponse<ProductStockEntryResponse>>builder()
                        .success(true)
                        .message("Historial de ingresos de stock obtenido exitosamente")
                        .data(page)
                        .build()
        );
    }

    @GetMapping("/reservations")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Listar reservas de stock retenidas en checkout (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<List<StockReservationResponse>>> getReservations(
            @PathVariable UUID tenantId
    ) {
        List<StockReservationResponse> reservations = inventoryService.getStockReservations(tenantId);
        return ResponseEntity.ok(
                ApiResponse.<List<StockReservationResponse>>builder()
                        .success(true)
                        .message("Reservas de stock obtenidas exitosamente")
                        .data(reservations)
                        .build()
        );
    }

    @PostMapping("/reservations/{paymentId}/release")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Liberar manualmente una reserva de stock retenida en checkout (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<StockReservationResponse>> releaseReservation(
            @PathVariable UUID tenantId,
            @PathVariable UUID paymentId
    ) {
        StockReservationResponse released = inventoryService.releaseStockReservation(tenantId, paymentId);
        return ResponseEntity.ok(
                ApiResponse.<StockReservationResponse>builder()
                        .success(true)
                        .message("Reserva de stock liberada exitosamente")
                        .data(released)
                        .build()
        );
    }

    @PostMapping("/reservations/release")
    @PreAuthorize("@tenantAccess.hasAnyRole(#tenantId, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).OWNER, T(lat.nexofood.api.modules.store.domain.TenantStaffRole).ADMIN)")
    @Operation(summary = "Liberar masivamente reservas de stock retenidas en checkout (solo OWNER o ADMIN)")
    public ResponseEntity<ApiResponse<BulkReleaseReservationsResponse>> releaseReservations(
            @PathVariable UUID tenantId,
            @RequestParam(defaultValue = "false") boolean onlyExpired
    ) {
        BulkReleaseReservationsResponse result = inventoryService.releaseStockReservations(tenantId, onlyExpired);
        return ResponseEntity.ok(
                ApiResponse.<BulkReleaseReservationsResponse>builder()
                        .success(true)
                        .message("Reservas de stock liberadas exitosamente")
                        .data(result)
                        .build()
        );
    }

    private LocalDate parseOptionalDate(String value, String paramName) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        try {
            return LocalDate.parse(trimmed);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(trimmed).toLocalDate();
            } catch (DateTimeParseException ex) {
                throw new BadRequestException("Formato de fecha inválido para '" + paramName + "': " + value);
            }
        }
    }
}
