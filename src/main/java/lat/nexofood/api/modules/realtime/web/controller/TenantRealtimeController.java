package lat.nexofood.api.modules.realtime.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lat.nexofood.api.common.response.ApiResponse;
import lat.nexofood.api.modules.realtime.application.service.RealtimeTicketService;
import lat.nexofood.api.modules.realtime.web.dto.RealtimeTicketResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/tenants/{tenantId}/realtime")
@RequiredArgsConstructor
@Tag(name = "Realtime - WebSocket", description = "Emisión de tickets efímeros para conexión WebSocket en tiempo real del restaurante")
public class TenantRealtimeController {

    private final RealtimeTicketService realtimeTicketService;

    @PostMapping("/ticket")
    @PreAuthorize("@tenantAccess.isMember(#tenantId)")
    @Operation(summary = "Emitir ticket efímero de un solo uso para conectar al canal WebSocket del restaurante")
    public ResponseEntity<ApiResponse<RealtimeTicketResponse>> issueRealtimeTicket(
            @PathVariable UUID tenantId
    ) {
        RealtimeTicketResponse response = realtimeTicketService.issueTicket(tenantId);
        return ResponseEntity.ok(
                ApiResponse.<RealtimeTicketResponse>builder()
                        .success(true)
                        .message("Ticket WebSocket generado exitosamente")
                        .data(response)
                        .build()
        );
    }
}
