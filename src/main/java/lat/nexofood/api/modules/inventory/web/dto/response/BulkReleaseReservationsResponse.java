package lat.nexofood.api.modules.inventory.web.dto.response;

import lombok.Builder;

@Builder
public record BulkReleaseReservationsResponse(
        int releasedCount,
        int restoredUnits
) {}
