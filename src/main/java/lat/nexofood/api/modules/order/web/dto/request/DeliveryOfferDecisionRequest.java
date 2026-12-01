package lat.nexofood.api.modules.order.web.dto.request;

import jakarta.validation.constraints.NotNull;
import lat.nexofood.api.modules.notification.web.dto.request.InvitationActionType;

public record DeliveryOfferDecisionRequest(
        @NotNull(message = "La decisión sobre la solicitud es obligatoria")
        InvitationActionType decision
) {}
