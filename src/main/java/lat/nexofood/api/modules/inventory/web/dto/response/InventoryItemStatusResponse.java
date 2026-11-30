package lat.nexofood.api.modules.inventory.web.dto.response;

import lombok.Builder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;

@Builder
public record InventoryItemStatusResponse(
        UUID productId,
        String productName,
        UUID categoryId,
        String categoryName,
        String imageUrl,
        Boolean isAvailable,
        Integer currentStock,
        BigDecimal lastUnitCost,
        Long totalEntriesCount,
        BigDecimal totalAccumulatedCost,
        OffsetDateTime updatedAt,
        Integer reservedQuantity
) {
    public InventoryItemStatusResponse {
        if (reservedQuantity == null) {
            reservedQuantity = 0;
        }
    }
}
