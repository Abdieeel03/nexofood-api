package lat.nexofood.api.modules.order.web.dto.request;

import jakarta.validation.constraints.NotNull;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;

public record DriverDeliveryStatusRequest(
        @NotNull(message = "El estado de delivery es obligatorio")
        DeliveryStatus deliveryStatus
) {}
