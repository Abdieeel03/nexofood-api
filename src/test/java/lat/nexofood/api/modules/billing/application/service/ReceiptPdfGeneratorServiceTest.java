package lat.nexofood.api.modules.billing.application.service;

import lat.nexofood.api.modules.order.domain.BillingType;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.web.dto.response.OrderItemResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ReceiptPdfGeneratorServiceTest {

    private final ReceiptPdfGeneratorService generator = new ReceiptPdfGeneratorService();

    @Test
    @DisplayName("Genera ticket PDF 80mm válido para Factura, Boleta y Nota de Pedido Nivel 0")
    void generatesValidTicketsForAllLevels() {
        Tenant tenantWithRuc = Tenant.builder()
                .id(UUID.randomUUID())
                .name("Burger Bros")
                .ruc("20100047218")
                .businessName("BURGER BROS S.A.C.")
                .fiscalAddress("AV. PARDO 450, MIRAFLORES")
                .build();

        OrderItemResponse item = OrderItemResponse.builder()
                .productName("Hamburguesa Clásica")
                .quantity(2)
                .unitPrice(new BigDecimal("25.00"))
                .subtotal(new BigDecimal("50.00"))
                .taxRate(new BigDecimal("18.00"))
                .taxAmount(new BigDecimal("9.00"))
                .build();

        OrderResponse facturaOrder = OrderResponse.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantWithRuc.getId())
                .tenantName("Burger Bros")
                .orderNumber("ORD-000001")
                .billingType(BillingType.FACTURA)
                .ruc("20123456789")
                .businessName("CLIENTE EMPRESA S.A.C.")
                .fiscalAddress("AV. AREQUIPA 1200")
                .receiptNumber("F001-00000001")
                .receiptIssuedAt(OffsetDateTime.now())
                .issuerRuc("20100047218")
                .issuerBusinessName("BURGER BROS S.A.C.")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.PENDIENTE)
                .subtotal(new BigDecimal("50.00"))
                .taxTotal(new BigDecimal("9.00"))
                .deliveryFee(new BigDecimal("5.00"))
                .total(new BigDecimal("64.00"))
                .items(List.of(item))
                .createdAt(OffsetDateTime.now())
                .build();

        ReceiptPdfGeneratorService.GeneratedPdf facturaPdf = generator.generateTicket80mm(facturaOrder, tenantWithRuc);
        assertEquals("F001-00000001.pdf", facturaPdf.filename());
        assertTrue(new String(facturaPdf.content(), 0, 5, StandardCharsets.US_ASCII).startsWith("%PDF-"));

        OrderResponse level0Order = OrderResponse.builder()
                .id(UUID.randomUUID())
                .tenantId(UUID.randomUUID())
                .tenantName("Tienda Sin RUC")
                .orderNumber("ORD-000002")
                .deliveryType(DeliveryType.TAKEAWAY)
                .status(OrderStatus.PENDIENTE)
                .customerFullName("Ana Gómez")
                .subtotal(new BigDecimal("50.00"))
                .taxTotal(new BigDecimal("0.00"))
                .deliveryFee(new BigDecimal("0.00"))
                .total(new BigDecimal("50.00"))
                .items(List.of(item))
                .createdAt(OffsetDateTime.now())
                .build();

        ReceiptPdfGeneratorService.GeneratedPdf notePdf = generator.generateTicket80mm(level0Order, null);
        assertEquals("ORD-000002.pdf", notePdf.filename());
        assertTrue(new String(notePdf.content(), 0, 5, StandardCharsets.US_ASCII).startsWith("%PDF-"));
    }
}
