package lat.nexofood.api.common.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeliveryFeeCalculatorTest {

    @Test
    @DisplayName("Calcula baseFee + (routeDistanceKm * pricePerKm) redondeado a 2 decimales HALF_UP")
    void calculatesFeeWithCustomPricePerKm() {
        BigDecimal fee = DeliveryFeeCalculator.calculate(
                new BigDecimal("3.00"),
                new BigDecimal("2.35"),
                new BigDecimal("1.50")
        );
        // 3.00 + (2.35 * 1.50) = 3.00 + 3.525 = 6.525 -> 6.53
        assertEquals(new BigDecimal("6.53"), fee);
    }

    @Test
    @DisplayName("Usa baseFee 0.00 y pricePerKm 1.50 por defecto cuando son null")
    void usesDefaultsWhenBaseFeeOrPricePerKmIsNull() {
        BigDecimal fee = DeliveryFeeCalculator.calculate(null, new BigDecimal("4.00"), null);
        assertEquals(new BigDecimal("6.00"), fee);
    }

    @Test
    @DisplayName("Ignora distancias nulas o negativas y retorna baseFee escalado a 2 decimales")
    void ignoresNullOrNegativeDistance() {
        DeliveryFeeCalculator calculator = new DeliveryFeeCalculator(new BigDecimal("2.00"));
        assertEquals(new BigDecimal("5.00"), calculator.calculateFee(new BigDecimal("5"), null));
        assertEquals(new BigDecimal("5.00"), calculator.calculateFee(new BigDecimal("5"), -3.2));
        assertEquals(new BigDecimal("11.00"), calculator.calculateFee(new BigDecimal("5.00"), 3.0));
    }
}
