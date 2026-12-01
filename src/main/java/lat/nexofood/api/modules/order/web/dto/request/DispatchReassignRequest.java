package lat.nexofood.api.modules.order.web.dto.request;

import java.util.UUID;

public record DispatchReassignRequest(
        UUID driverUserId
) {}
