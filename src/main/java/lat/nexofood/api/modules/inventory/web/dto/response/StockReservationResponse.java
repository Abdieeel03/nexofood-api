package lat.nexofood.api.modules.inventory.web.dto.response;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Builder
public record StockReservationResponse(
        UUID paymentId,
        String mpOrderId,
        String customerName,
        String customerEmail,
        String customerPhone,
        BigDecimal totalAmount,
        String currency,
        OffsetDateTime createdAt,
        OffsetDateTime expiresAt,
        Boolean expired,
        List<StockReservationItemResponse> items
) {}
