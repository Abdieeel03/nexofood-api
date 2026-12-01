package lat.nexofood.api.modules.store.application.service.delivery;

import lat.nexofood.api.common.util.DeliveryFeeCalculator;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeliveryPricingServiceTest {

    private final DeliveryPricingService service =
            new DeliveryPricingService(new DeliveryFeeCalculator(new BigDecimal("1.50")));

    @Test
    @DisplayName("Aplica tope máximo y envío gratis cuando el subtotal alcanza el mínimo")
    void appliesMaxCapAndFreeDeliveryThreshold() {
        Tenant tenant = Tenant.builder()
                .defaultDeliveryFee(new BigDecimal("5.00"))
                .maxDeliveryFee(new BigDecimal("10.00"))
                .freeDeliveryMinSubtotal(new BigDecimal("60.00"))
                .build();

        // 5.00 + (6.00 * 1.50) = 14.00 -> capped at 10.00; subtotal 45.00 < 60.00 -> faltan 15.00
        DeliveryPriceQuote belowThreshold = service.quote(
                tenant,
                DeliveryType.DELIVERY,
                new BigDecimal("6.00"),
                new BigDecimal("45.00")
        );
        assertEquals(new BigDecimal("10.00"), belowThreshold.deliveryFee());
        assertEquals(new BigDecimal("10.00"), belowThreshold.originalDeliveryFee());
        assertTrue(belowThreshold.cappedByMaxFee());
        assertFalse(belowThreshold.freeDeliveryApplied());
        assertEquals(new BigDecimal("15.00"), belowThreshold.amountForFreeDelivery());

        // subtotal 60.00 >= 60.00 -> envío gratis (0.00), preservando originalDeliveryFee 10.00
        DeliveryPriceQuote atThreshold = service.quote(
                tenant,
                DeliveryType.DELIVERY,
                new BigDecimal("6.00"),
                new BigDecimal("60.00")
        );
        assertEquals(new BigDecimal("0.00"), atThreshold.deliveryFee());
        assertEquals(new BigDecimal("10.00"), atThreshold.originalDeliveryFee());
        assertTrue(atThreshold.cappedByMaxFee());
        assertTrue(atThreshold.freeDeliveryApplied());
        assertEquals(new BigDecimal("0.00"), atThreshold.amountForFreeDelivery());
    }

    @Test
    @DisplayName("Retorna 0.00 para TAKEAWAY y DINE_IN")
    void returnsZeroForNonDeliveryOrders() {
        Tenant tenant = Tenant.builder()
                .defaultDeliveryFee(new BigDecimal("6.50"))
                .freeDeliveryMinSubtotal(new BigDecimal("50.00"))
                .build();

        DeliveryPriceQuote takeaway = service.quote(
                tenant,
                DeliveryType.TAKEAWAY,
                new BigDecimal("3.00"),
                new BigDecimal("20.00")
        );
        assertEquals(new BigDecimal("0.00"), takeaway.deliveryFee());
        assertEquals(new BigDecimal("0.00"), takeaway.originalDeliveryFee());
        assertFalse(takeaway.freeDeliveryApplied());
        assertNull(takeaway.amountForFreeDelivery());
    }
}
