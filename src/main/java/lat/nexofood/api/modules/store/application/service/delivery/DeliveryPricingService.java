package lat.nexofood.api.modules.store.application.service.delivery;

import lat.nexofood.api.common.util.DeliveryFeeCalculator;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Servicio único para calcular la tarifa de delivery en estimaciones previas
 * y al momento de construir una orden, aplicando tope máximo y envío gratis por monto mínimo.
 */
@Service
public class DeliveryPricingService {

    private final DeliveryFeeCalculator deliveryFeeCalculator;

    public DeliveryPricingService() {
        this(new DeliveryFeeCalculator());
    }

    @Autowired
    public DeliveryPricingService(@Autowired(required = false) DeliveryFeeCalculator deliveryFeeCalculator) {
        this.deliveryFeeCalculator = deliveryFeeCalculator != null
                ? deliveryFeeCalculator
                : new DeliveryFeeCalculator();
    }

    public DeliveryPriceQuote quote(
            Tenant tenant,
            DeliveryType deliveryType,
            double estimatedRouteDistanceKm,
            BigDecimal itemsSubtotal
    ) {
        BigDecimal distance = Double.isFinite(estimatedRouteDistanceKm) && estimatedRouteDistanceKm > 0
                ? BigDecimal.valueOf(estimatedRouteDistanceKm)
                : BigDecimal.ZERO;
        return quote(tenant, deliveryType, distance, itemsSubtotal);
    }

    public DeliveryPriceQuote quote(
            Tenant tenant,
            DeliveryType deliveryType,
            BigDecimal estimatedRouteDistanceKm,
            BigDecimal itemsSubtotal
    ) {
        BigDecimal zero = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal freeMin = tenant != null && tenant.getFreeDeliveryMinSubtotal() != null
                && tenant.getFreeDeliveryMinSubtotal().compareTo(BigDecimal.ZERO) > 0
                ? tenant.getFreeDeliveryMinSubtotal().setScale(2, RoundingMode.HALF_UP)
                : null;
        BigDecimal maxFee = tenant != null && tenant.getMaxDeliveryFee() != null
                && tenant.getMaxDeliveryFee().compareTo(BigDecimal.ZERO) >= 0
                ? tenant.getMaxDeliveryFee().setScale(2, RoundingMode.HALF_UP)
                : null;

        if (tenant == null || deliveryType != DeliveryType.DELIVERY) {
            return DeliveryPriceQuote.builder()
                    .deliveryFee(zero)
                    .originalDeliveryFee(zero)
                    .freeDeliveryApplied(false)
                    .cappedByMaxFee(false)
                    .freeDeliveryMinSubtotal(freeMin)
                    .maxDeliveryFee(maxFee)
                    .amountForFreeDelivery(null)
                    .build();
        }

        BigDecimal uncappedFee = deliveryFeeCalculator.calculateFee(
                tenant.getDefaultDeliveryFee(),
                estimatedRouteDistanceKm
        );
        BigDecimal originalFee = uncappedFee;
        boolean cappedByMaxFee = false;
        if (maxFee != null && uncappedFee.compareTo(maxFee) > 0) {
            originalFee = maxFee;
            cappedByMaxFee = true;
        }

        BigDecimal normalizedSubtotal = itemsSubtotal != null && itemsSubtotal.compareTo(BigDecimal.ZERO) >= 0
                ? itemsSubtotal.setScale(2, RoundingMode.HALF_UP)
                : null;

        boolean freeDeliveryApplied = freeMin != null
                && normalizedSubtotal != null
                && normalizedSubtotal.compareTo(freeMin) >= 0;

        BigDecimal finalFee = freeDeliveryApplied ? zero : originalFee;
        BigDecimal amountForFreeDelivery = null;
        if (freeMin != null && normalizedSubtotal != null) {
            BigDecimal diff = freeMin.subtract(normalizedSubtotal);
            amountForFreeDelivery = diff.compareTo(BigDecimal.ZERO) > 0
                    ? diff.setScale(2, RoundingMode.HALF_UP)
                    : zero;
        }

        return DeliveryPriceQuote.builder()
                .deliveryFee(finalFee)
                .originalDeliveryFee(originalFee)
                .freeDeliveryApplied(freeDeliveryApplied)
                .cappedByMaxFee(cappedByMaxFee)
                .freeDeliveryMinSubtotal(freeMin)
                .maxDeliveryFee(maxFee)
                .amountForFreeDelivery(amountForFreeDelivery)
                .build();
    }
}
