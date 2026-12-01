package lat.nexofood.api.modules.inventory.web.dto.response;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record ProductStockEntryResponse(
        UUID id,
        UUID tenantId,
        UUID productId,
        String productName,
        UUID productStockId,
        Integer quantity,
        BigDecimal unitCost,
        BigDecimal totalCost,
        Integer currentStock,
        String notes,
        UUID createdBy,
        OffsetDateTime createdAt
) {}
