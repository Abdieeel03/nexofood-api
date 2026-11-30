package lat.nexofood.api.modules.inventory.web.dto.response;

import lombok.Builder;

import java.math.BigDecimal;
import java.util.UUID;

@Builder
public record StockReservationItemResponse(
        UUID productId,
        String productName,
        Integer quantity,
        BigDecimal unitPrice
) {}
