package lat.nexofood.api.modules.billing.application.service;

import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;
import lat.nexofood.api.modules.order.domain.BillingType;
import lat.nexofood.api.modules.order.web.dto.response.OrderItemResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.springframework.stereotype.Service;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Genera comprobantes de referencia (Boleta, Factura) y Notas de Pedido
 * en formato ticket térmico de 80 mm usando OpenPDF.
 */
@Service
public class ReceiptPdfGeneratorService {

    private static final float TICKET_WIDTH_PT = 226.77f; // 80 mm
    private static final float MARGIN_PT = 10f;
    private static final ZoneId LIMA_ZONE = ZoneId.of("America/Lima");
    private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private static final Font FONT_TITLE = new Font(Font.HELVETICA, 9.5f, Font.BOLD, Color.BLACK);
    private static final Font FONT_SUBTITLE = new Font(Font.HELVETICA, 8f, Font.BOLD, Color.BLACK);
    private static final Font FONT_BODY = new Font(Font.HELVETICA, 7.5f, Font.NORMAL, Color.BLACK);
    private static final Font FONT_BODY_BOLD = new Font(Font.HELVETICA, 7.5f, Font.BOLD, Color.BLACK);
    private static final Font FONT_SMALL = new Font(Font.HELVETICA, 6.5f, Font.NORMAL, new Color(80, 80, 80));

    public record GeneratedPdf(byte[] content, String filename) {}

    public GeneratedPdf generateTicket80mm(OrderResponse order, Tenant tenant) {
        List<OrderItemResponse> items = order.items() != null ? order.items() : List.of();
        float estimatedHeight = Math.max(440f, 360f + (items.size() * 26f));
        Rectangle pageSize = new Rectangle(TICKET_WIDTH_PT, estimatedHeight);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Document document = new Document(pageSize, MARGIN_PT, MARGIN_PT, MARGIN_PT, MARGIN_PT);

        try {
            PdfWriter.getInstance(document, baos);
            document.open();

            boolean isFiscalReceipt = order.receiptNumber() != null && !order.receiptNumber().isBlank();
            String issuerName = firstNonBlank(order.issuerBusinessName(), tenant != null ? tenant.getBusinessName() : null, order.tenantName());
            String commercialName = order.tenantName();
            String issuerRuc = firstNonBlank(order.issuerRuc(), tenant != null ? tenant.getRuc() : null);
            String issuerAddress = firstNonBlank(order.issuerFiscalAddress(), tenant != null ? tenant.getFiscalAddress() : null, tenant != null ? tenant.getAddress() : null);

            // Cabecera del comercio
            addCenteredParagraph(document, safeUpper(commercialName), FONT_TITLE, 2f);
            if (issuerName != null && !issuerName.equalsIgnoreCase(commercialName)) {
                addCenteredParagraph(document, issuerName, FONT_BODY_BOLD, 1.5f);
            }
            if (issuerRuc != null) {
                addCenteredParagraph(document, "R.U.C.: " + issuerRuc, FONT_BODY_BOLD, 1.5f);
            }
            if (issuerAddress != null) {
                addCenteredParagraph(document, issuerAddress, FONT_SMALL, 3f);
            }

            addSeparator(document);

            // Tipo y número de documento
            String docTitle = resolveDocumentTitle(order, isFiscalReceipt);
            String docNumber = isFiscalReceipt ? order.receiptNumber() : order.orderNumber();
            addCenteredParagraph(document, docTitle, FONT_SUBTITLE, 1.5f);
            addCenteredParagraph(document, docNumber, FONT_TITLE, 3f);

            addSeparator(document);

            // Datos de emisión y cliente
            OffsetDateTime issuedAt = order.receiptIssuedAt() != null ? order.receiptIssuedAt() : order.createdAt();
            String formattedDate = issuedAt != null
                    ? issuedAt.atZoneSameInstant(LIMA_ZONE).format(DATE_FORMAT)
                    : "-";
            addKeyValueLine(document, "Fecha:", formattedDate);
            addKeyValueLine(document, "Pedido:", order.orderNumber());
            if (order.deliveryType() != null) {
                addKeyValueLine(document, "Modalidad:", formatDeliveryType(order.deliveryType().name()));
            }
            if (order.tableNumber() != null && !order.tableNumber().isBlank()) {
                addKeyValueLine(document, "Mesa:", order.tableNumber());
            }

            if (order.billingType() == BillingType.FACTURA && order.ruc() != null) {
                addKeyValueLine(document, "RUC Cliente:", order.ruc());
                if (order.businessName() != null) {
                    addKeyValueLine(document, "Razón Social:", order.businessName());
                }
                if (order.fiscalAddress() != null) {
                    addKeyValueLine(document, "Dir. Fiscal:", order.fiscalAddress());
                }
            } else if (order.billingType() == BillingType.BOLETA && order.dni() != null) {
                addKeyValueLine(document, "DNI:", order.dni());
                String clientName = firstNonBlank(order.customerBillingName(), order.customerFullName());
                if (clientName != null) {
                    addKeyValueLine(document, "Cliente:", clientName);
                }
            } else if (order.customerFullName() != null) {
                addKeyValueLine(document, "Cliente:", order.customerFullName());
            }

            if (order.deliveryAddress() != null && !order.deliveryAddress().isBlank()) {
                addKeyValueLine(document, "Entrega:", order.deliveryAddress());
            }

            addSeparator(document);

            // Tabla de ítems
            PdfPTable itemsTable = new PdfPTable(new float[]{0.9f, 3.3f, 1.5f});
            itemsTable.setWidthPercentage(100);
            itemsTable.setSpacingBefore(2f);
            itemsTable.setSpacingAfter(3f);

            addHeaderCell(itemsTable, "Cant", Element.ALIGN_LEFT);
            addHeaderCell(itemsTable, "Descripción", Element.ALIGN_LEFT);
            addHeaderCell(itemsTable, "Total", Element.ALIGN_RIGHT);

            for (OrderItemResponse item : items) {
                String qtyText = item.quantity() != null ? item.quantity().toString() : "1";
                String desc = item.productName() != null ? item.productName() : "Producto";
                if (item.notes() != null && !item.notes().isBlank()) {
                    desc += "\n(" + item.notes().trim() + ")";
                }
                BigDecimal lineAmount = (item.subtotal() != null ? item.subtotal() : BigDecimal.ZERO)
                        .add(item.taxAmount() != null ? item.taxAmount() : BigDecimal.ZERO);

                addItemCell(itemsTable, qtyText, Element.ALIGN_LEFT);
                addItemCell(itemsTable, desc, Element.ALIGN_LEFT);
                addItemCell(itemsTable, formatAmount(lineAmount), Element.ALIGN_RIGHT);
            }

            if (order.deliveryFee() != null && order.deliveryFee().compareTo(BigDecimal.ZERO) > 0) {
                addItemCell(itemsTable, "1", Element.ALIGN_LEFT);
                addItemCell(itemsTable, "Servicio de Delivery", Element.ALIGN_LEFT);
                addItemCell(itemsTable, formatAmount(order.deliveryFee()), Element.ALIGN_RIGHT);
            }

            document.add(itemsTable);
            addSeparator(document);

            // Totales
            addTotalLine(document, "OP. GRAVADA / SUBTOTAL:", formatCurrency(order.subtotal()), false);
            if (order.taxTotal() != null && order.taxTotal().compareTo(BigDecimal.ZERO) > 0) {
                addTotalLine(document, "IGV:", formatCurrency(order.taxTotal()), false);
            }
            if (order.deliveryFee() != null && order.deliveryFee().compareTo(BigDecimal.ZERO) > 0) {
                addTotalLine(document, "DELIVERY:", formatCurrency(order.deliveryFee()), false);
            }
            addTotalLine(document, "TOTAL A PAGAR:", formatCurrency(order.total()), true);

            addSeparator(document);

            // Pie de página
            String footerText = isFiscalReceipt
                    ? "Comprobante interno de referencia generado por NexoFood. Sujeto a registro manual ante SUNAT por el establecimiento."
                    : "Nota de pedido interna generada por NexoFood. Documento sin valor tributario.";
            addCenteredParagraph(document, footerText, FONT_SMALL, 2f);
            addCenteredParagraph(document, "¡Gracias por su preferencia!", FONT_BODY_BOLD, 0f);

            document.close();
        } catch (Exception ex) {
            throw new IllegalStateException("No se pudo generar el PDF del ticket del pedido " + order.orderNumber(), ex);
        }

        String prefix = order.receiptNumber() != null && !order.receiptNumber().isBlank()
                ? order.receiptNumber()
                : order.orderNumber();
        return new GeneratedPdf(baos.toByteArray(), prefix + ".pdf");
    }

    private String resolveDocumentTitle(OrderResponse order, boolean isFiscalReceipt) {
        if (!isFiscalReceipt) {
            return "NOTA DE PEDIDO";
        }
        return order.billingType() == BillingType.FACTURA
                ? "FACTURA"
                : "BOLETA DE VENTA";
    }

    private String formatDeliveryType(String type) {
        return switch (type) {
            case "DELIVERY" -> "Delivery";
            case "TAKEAWAY" -> "Para llevar";
            case "DINE_IN" -> "En local";
            default -> type;
        };
    }

    private void addCenteredParagraph(Document doc, String text, Font font, float spacingAfter) throws Exception {
        if (text == null || text.isBlank()) {
            return;
        }
        Paragraph p = new Paragraph(text, font);
        p.setAlignment(Element.ALIGN_CENTER);
        p.setSpacingAfter(spacingAfter);
        doc.add(p);
    }

    private void addSeparator(Document doc) throws Exception {
        Paragraph p = new Paragraph("------------------------------------------------", FONT_SMALL);
        p.setAlignment(Element.ALIGN_CENTER);
        p.setSpacingBefore(1f);
        p.setSpacingAfter(2f);
        doc.add(p);
    }

    private void addKeyValueLine(Document doc, String key, String value) throws Exception {
        if (value == null || value.isBlank()) {
            return;
        }
        Paragraph p = new Paragraph();
        p.setSpacingAfter(1.5f);
        p.add(new Phrase(key + " ", FONT_BODY_BOLD));
        p.add(new Phrase(value, FONT_BODY));
        doc.add(p);
    }

    private void addHeaderCell(PdfPTable table, String text, int alignment) {
        PdfPCell cell = new PdfPCell(new Phrase(text, FONT_BODY_BOLD));
        cell.setHorizontalAlignment(alignment);
        cell.setBorder(Rectangle.BOTTOM);
        cell.setBorderWidthBottom(0.5f);
        cell.setPaddingBottom(3f);
        table.addCell(cell);
    }

    private void addItemCell(PdfPTable table, String text, int alignment) {
        PdfPCell cell = new PdfPCell(new Phrase(text, FONT_BODY));
        cell.setHorizontalAlignment(alignment);
        cell.setBorder(Rectangle.NO_BORDER);
        cell.setPaddingTop(2f);
        cell.setPaddingBottom(2f);
        table.addCell(cell);
    }

    private void addTotalLine(Document doc, String label, String value, boolean highlight) throws Exception {
        PdfPTable table = new PdfPTable(new float[]{2.5f, 1.5f});
        table.setWidthPercentage(100);
        Font font = highlight ? FONT_SUBTITLE : FONT_BODY;

        PdfPCell left = new PdfPCell(new Phrase(label, font));
        left.setBorder(Rectangle.NO_BORDER);
        left.setHorizontalAlignment(Element.ALIGN_LEFT);
        left.setPaddingTop(1f);
        left.setPaddingBottom(1f);

        PdfPCell right = new PdfPCell(new Phrase(value, font));
        right.setBorder(Rectangle.NO_BORDER);
        right.setHorizontalAlignment(Element.ALIGN_RIGHT);
        right.setPaddingTop(1f);
        right.setPaddingBottom(1f);

        table.addCell(left);
        table.addCell(right);
        doc.add(table);
    }

    private String formatAmount(BigDecimal amount) {
        BigDecimal safe = amount != null ? amount : BigDecimal.ZERO;
        return safe.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private String formatCurrency(BigDecimal amount) {
        return "S/ " + formatAmount(amount);
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private String safeUpper(String value) {
        return value != null ? value.trim().toUpperCase() : "";
    }
}
