package lat.nexofood.api.modules.store.application.service.delivery;

import lombok.Builder;

import java.math.BigDecimal;

/**
 * Resultado unificado del cálculo de tarifa de envío para estimaciones y checkout.
 */
@Builder
public record DeliveryPriceQuote(
        BigDecimal deliveryFee,
        BigDecimal originalDeliveryFee,
        boolean freeDeliveryApplied,
        boolean cappedByMaxFee,
        BigDecimal freeDeliveryMinSubtotal,
        BigDecimal maxDeliveryFee,
        BigDecimal amountForFreeDelivery
) {}
