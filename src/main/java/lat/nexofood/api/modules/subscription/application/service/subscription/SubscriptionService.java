package lat.nexofood.api.modules.subscription.application.service.subscription;

import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCreateRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionResponse;

public interface SubscriptionService {

    SubscriptionResponse startTrial(SubscriptionCreateRequest request);

    SubscriptionResponse getMySubscription();

    SubscriptionResponse cancel();
}
