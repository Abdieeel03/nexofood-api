package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.modules.notification.web.dto.request.InvitationActionType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.web.dto.response.DeliveryOfferResponse;
import lat.nexofood.api.modules.order.web.dto.response.DispatchOverviewResponse;
import lat.nexofood.api.modules.order.web.dto.response.DriverAvailabilityResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;

import java.util.List;
import java.util.UUID;

public interface DeliveryDispatchService {

    void onOrderReadyForDelivery(Order order);

    void cancelPendingOffersForOrder(UUID orderId);

    DriverAvailabilityResponse getDriverAvailability(UUID tenantId);

    DriverAvailabilityResponse updateDriverAvailability(UUID tenantId, boolean isAvailable);

    List<DeliveryOfferResponse> getPendingOffersForCurrentDriver(UUID tenantId);

    DeliveryOfferResponse respondToOffer(UUID tenantId, UUID offerId, InvitationActionType decision);

    DispatchOverviewResponse getDispatchOverview(UUID tenantId);

    OrderResponse reassignOrderDriver(UUID tenantId, UUID orderId, UUID driverUserId);

    OrderResponse triggerAutoDispatch(UUID tenantId, UUID orderId);
}
