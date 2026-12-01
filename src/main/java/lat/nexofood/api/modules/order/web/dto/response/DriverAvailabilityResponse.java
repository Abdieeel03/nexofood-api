package lat.nexofood.api.modules.order.web.dto.response;

import lombok.Builder;

@Builder
public record DriverAvailabilityResponse(
        Boolean isAvailable,
        Long activeAssignedCount,
        Boolean canSetUnavailable
) {}
