package lat.nexofood.api.modules.order.web.dto.request;

import jakarta.validation.constraints.NotNull;

public record DriverAvailabilityUpdateRequest(
        @NotNull(message = "El estado de disponibilidad es obligatorio")
        Boolean isAvailable
) {}
