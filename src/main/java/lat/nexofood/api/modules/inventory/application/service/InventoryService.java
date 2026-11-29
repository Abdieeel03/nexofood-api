package lat.nexofood.api.modules.inventory.application.service;

import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.modules.inventory.web.dto.request.ProductStockEntryRequest;
import lat.nexofood.api.modules.inventory.web.dto.response.InventoryItemStatusResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.ProductStockEntryResponse;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.UUID;

public interface InventoryService {

    PageResponse<InventoryItemStatusResponse> getInventoryStatus(
            UUID tenantId,
            UUID categoryId,
            String search,
            Boolean availableOnly,
            Pageable pageable
    );

    ProductStockEntryResponse registerStockEntry(UUID tenantId, ProductStockEntryRequest request);

    PageResponse<ProductStockEntryResponse> getStockEntries(
            UUID tenantId,
            UUID productId,
            LocalDate fromDate,
            LocalDate toDate,
            Pageable pageable
    );
}
