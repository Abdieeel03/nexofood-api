package lat.nexofood.api.modules.tracking.web.mapper;

import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeliveryTrackingMapperTest {

    private final DeliveryTrackingMapper mapper = new DeliveryTrackingMapper();

    @Test
    @DisplayName("resolveEtaMessage: refleja los estados del repartidor antes de salir a ruta aunque exista ETA estimado")
    void resolveEtaMessageReflectsDeliveryStagesBeforeInTransit() {
        User driver = User.builder()
                .id(UUID.randomUUID())
                .fullName("Luis Repartidor")
                .build();

        Order order = Order.builder()
                .id(UUID.randomUUID())
                .orderNumber("ORD-000100")
                .deliveryType(DeliveryType.DELIVERY)
                .status(OrderStatus.PENDIENTE)
                .estimatedDeliveryMinutes(18)
                .build();

        assertEquals("Tu pedido está pendiente de confirmación", mapEtaMessage(order));

        order.setStatus(OrderStatus.EN_PREPARACION);
        assertEquals("Tu pedido se está preparando en cocina", mapEtaMessage(order));

        order.setStatus(OrderStatus.LISTO_PARA_ENTREGA);
        order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
        assertEquals("Tu pedido está listo y esperando al repartidor", mapEtaMessage(order));

        order.setDeliveryStaff(driver);
        assertEquals("Tu pedido está listo, el repartidor va camino al local", mapEtaMessage(order));

        order.setDeliveryStatus(DeliveryStatus.REPARTIDOR_LLEGO);
        assertEquals("El repartidor llegó al local y está recogiendo tu pedido", mapEtaMessage(order));

        order.setStatus(OrderStatus.EN_CAMINO);
        order.setDeliveryStatus(DeliveryStatus.EN_CAMINO);
        assertEquals("Tu pedido estará en tu casa en ~18 min", mapEtaMessage(order));

        order.setEstimatedDeliveryMinutes(null);
        assertEquals("El repartidor está en camino a tu domicilio", mapEtaMessage(order));

        order.setStatus(OrderStatus.ENTREGADO);
        order.setDeliveryStatus(DeliveryStatus.ENTREGADO);
        assertEquals("Tu pedido ha sido entregado", mapEtaMessage(order));

        order.setStatus(OrderStatus.CANCELADO);
        assertEquals("Tu pedido fue cancelado", mapEtaMessage(order));
    }

    @Test
    @DisplayName("resolveEtaMessage: para pedidos sin reparto listos indica que está listo para recoger")
    void resolveEtaMessageHandlesNonDeliveryReadyOrder() {
        Order takeaway = Order.builder()
                .id(UUID.randomUUID())
                .orderNumber("ORD-000101")
                .deliveryType(DeliveryType.TAKEAWAY)
                .status(OrderStatus.LISTO_PARA_ENTREGA)
                .deliveryStatus(DeliveryStatus.NO_REPARTO)
                .build();

        assertEquals("Tu pedido está listo para recoger", mapEtaMessage(takeaway));
    }

    private String mapEtaMessage(Order order) {
        DeliveryTrackingResponse response = mapper.toResponse(order, null, Collections.emptyList(), false, false);
        return response.etaMessage();
    }
}
