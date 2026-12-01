package lat.nexofood.api.modules.order.web.mapper;

import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderItem;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class OrderMapperTest {

    @Test
    @DisplayName("OrderMapper y OrderItemMapper deben calcular total y subtotal cuando la BD devuelve null")
    void shouldFallbackComputeTotalAndItemSubtotalWhenNull() {
        OrderItemMapper itemMapper = new OrderItemMapper();
        OrderMapper orderMapper = new OrderMapper(itemMapper);

        OrderItem item = OrderItem.builder()
                .id(UUID.randomUUID())
                .productName("Cachangas Rellenas")
                .unitPrice(new BigDecimal("14.32"))
                .quantity(2)
                .subtotal(null)
                .taxRate(new BigDecimal("18.00"))
                .taxAmount(new BigDecimal("5.16"))
                .build();

        Order order = Order.builder()
                .id(UUID.randomUUID())
                .orderNumber("ORD-0001")
                .status(OrderStatus.PENDIENTE)
                .subtotal(new BigDecimal("28.64"))
                .taxTotal(new BigDecimal("5.16"))
                .deliveryFee(new BigDecimal("0.00"))
                .total(null)
                .items(List.of(item))
                .build();

        OrderResponse response = orderMapper.toResponse(order);

        assertThat(response.total()).isEqualByComparingTo("33.80");
        assertThat(response.items()).hasSize(1);
        assertThat(response.items().get(0).subtotal()).isEqualByComparingTo("28.64");
    }
}
