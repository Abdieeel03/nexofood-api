package lat.nexofood.api.modules.order.web.dto.response;

import lombok.Builder;

import java.util.List;

@Builder
public record DispatchOverviewResponse(
        List<DispatchDriverSummaryResponse> drivers,
        List<DispatchOrderSummaryResponse> unassignedOrders,
        List<DispatchOrderSummaryResponse> activeDeliveries
) {}
