package lat.nexofood.api.modules.subscription.application.service.subscription;

import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.subscription.domain.Subscription;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
import lat.nexofood.api.modules.subscription.web.dto.request.SubscriptionCheckoutRequest;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionCheckoutResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionPaymentConfigResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionPaymentResponse;
import lat.nexofood.api.modules.subscription.web.dto.response.SubscriptionResponse;

import java.util.List;
import java.util.UUID;

public interface SubscriptionBillingService {

    SubscriptionPaymentConfigResponse getPaymentConfig();

    SubscriptionResponse startTrialWithCard(User user, SubscriptionPlan plan, String cardTokenId, String payerEmail);

    SubscriptionCheckoutResponse startCheckout(SubscriptionCheckoutRequest request);

    SubscriptionCheckoutResponse startCheckout(UUID planId);

    void processPreapprovalNotification(String preapprovalId);

    void processAuthorizedPaymentNotification(String authorizedPaymentId);

    void cancelPreapproval(Subscription subscription);

    List<SubscriptionPaymentResponse> getMyPayments();

    SubscriptionResponse syncMySubscription();
}
