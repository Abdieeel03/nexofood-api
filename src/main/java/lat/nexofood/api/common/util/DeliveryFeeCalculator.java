package lat.nexofood.api.common.util;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Utility and Spring component for calculating delivery fees from a base fee,
 * route distance in kilometers, and configured per-kilometer rate.
 */
@Component
public class DeliveryFeeCalculator {

    public static final BigDecimal DEFAULT_PRICE_PER_KM = new BigDecimal("1.50");

    private final BigDecimal pricePerKm;

    public DeliveryFeeCalculator() {
        this.pricePerKm = DEFAULT_PRICE_PER_KM;
    }

    @Autowired
    public DeliveryFeeCalculator(@Value("${app.delivery.price-per-km:1.50}") BigDecimal pricePerKm) {
        this.pricePerKm = pricePerKm != null && pricePerKm.compareTo(BigDecimal.ZERO) >= 0
                ? pricePerKm
                : DEFAULT_PRICE_PER_KM;
    }

    public BigDecimal getPricePerKm() {
        return pricePerKm;
    }

    public BigDecimal calculateFee(BigDecimal baseFee, BigDecimal routeDistanceKm) {
        return calculate(baseFee, routeDistanceKm, pricePerKm);
    }

    public BigDecimal calculateFee(BigDecimal baseFee, double routeDistanceKm) {
        return calculate(baseFee, routeDistanceKm, pricePerKm);
    }

    public static BigDecimal calculate(BigDecimal baseFee, BigDecimal routeDistanceKm) {
        return calculate(baseFee, routeDistanceKm, DEFAULT_PRICE_PER_KM);
    }

    public static BigDecimal calculate(BigDecimal baseFee, double routeDistanceKm) {
        return calculate(baseFee, routeDistanceKm, DEFAULT_PRICE_PER_KM);
    }

    public static BigDecimal calculate(BigDecimal baseFee, double routeDistanceKm, BigDecimal pricePerKm) {
        BigDecimal distance = Double.isFinite(routeDistanceKm) && routeDistanceKm > 0
                ? BigDecimal.valueOf(routeDistanceKm)
                : BigDecimal.ZERO;
        return calculate(baseFee, distance, pricePerKm);
    }

    public static BigDecimal calculate(BigDecimal baseFee, BigDecimal routeDistanceKm, BigDecimal pricePerKm) {
        BigDecimal effectiveBaseFee = baseFee != null && baseFee.compareTo(BigDecimal.ZERO) > 0
                ? baseFee
                : BigDecimal.ZERO;
        BigDecimal effectiveDistance = routeDistanceKm != null && routeDistanceKm.compareTo(BigDecimal.ZERO) > 0
                ? routeDistanceKm
                : BigDecimal.ZERO;
        BigDecimal effectivePricePerKm = pricePerKm != null && pricePerKm.compareTo(BigDecimal.ZERO) >= 0
                ? pricePerKm
                : DEFAULT_PRICE_PER_KM;

        return effectiveBaseFee
                .add(effectiveDistance.multiply(effectivePricePerKm))
                .setScale(2, RoundingMode.HALF_UP);
    }
}
