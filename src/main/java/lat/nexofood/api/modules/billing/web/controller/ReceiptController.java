package lat.nexofood.api.modules.billing.web.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lat.nexofood.api.modules.billing.application.service.ReceiptPdfGeneratorService;
import lat.nexofood.api.modules.order.application.service.OrderService;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Tag(name = "Billing - Receipt PDF", description = "Descarga de Boleta, Factura o Nota de Pedido en formato ticket 80mm")
public class ReceiptController {

    private final OrderService orderService;
    private final TenantRepository tenantRepository;
    private final ReceiptPdfGeneratorService pdfGeneratorService;

    @GetMapping("/api/v1/store/{slug}/orders/{orderId}/receipt.pdf")
    @Operation(summary = "Descargar ticket PDF (80mm) de mi pedido (Boleta, Factura o Nota de Pedido)")
    public ResponseEntity<byte[]> downloadStorefrontReceipt(
            @PathVariable String slug,
            @PathVariable UUID orderId
    ) {
        OrderResponse order = orderService.getMyOrderDetailBySlug(slug, orderId);
        Tenant tenant = tenantRepository.findById(order.tenantId()).orElse(null);
        return buildPdfResponse(pdfGeneratorService.generateTicket80mm(order, tenant));
    }

    @GetMapping("/api/v1/tenants/{tenantId}/orders/{orderId}/receipt.pdf")
    @PreAuthorize("@tenantAccess.isMember(#tenantId)")
    @Operation(summary = "Descargar ticket PDF (80mm) de un pedido del restaurante (Boleta, Factura o Nota de Pedido)")
    public ResponseEntity<byte[]> downloadBackofficeReceipt(
            @PathVariable UUID tenantId,
            @PathVariable UUID orderId
    ) {
        OrderResponse order = orderService.findByIdAndTenant(orderId, tenantId);
        Tenant tenant = tenantRepository.findById(tenantId).orElse(null);
        return buildPdfResponse(pdfGeneratorService.generateTicket80mm(order, tenant));
    }

    private ResponseEntity<byte[]> buildPdfResponse(ReceiptPdfGeneratorService.GeneratedPdf pdf) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        headers.setContentDisposition(ContentDisposition.inline().filename(pdf.filename()).build());
        return ResponseEntity.ok()
                .headers(headers)
                .body(pdf.content());
    }
}
