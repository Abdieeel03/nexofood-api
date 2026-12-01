package lat.nexofood.api.modules.order.web.mapper;

import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.web.dto.response.OrderItemResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class OrderMapper {

    private final OrderItemMapper orderItemMapper;

    public OrderResponse toResponse(Order order) {
        if (order == null) {
            return null;
        }

        List<OrderItemResponse> itemResponses = order.getItems() != null
                ? order.getItems().stream().map(orderItemMapper::toResponse).toList()
                : Collections.emptyList();

        UUID customerId = null;
        UUID customerUserId = null;
        String customerFullName = null;
        String customerEmail = null;
        String customerPhone = null;

        TenantCustomer customer = order.getCustomer();
        if (customer != null) {
            User customerUser = customer.getUser();
            if (customerUser != null) {
                customerUserId = customerUser.getId();
                customerId = customerUserId;
                customerFullName = customerUser.getFullName();
                customerEmail = customerUser.getEmail();
                customerPhone = customerUser.getPhone();
            }
            if (customerId == null && customer.getId() != null) {
                customerId = customer.getId().getUserId();
                customerUserId = customerId;
            }
        }

        Tenant tenant = order.getTenant();
        User deliveryStaff = order.getDeliveryStaff();

        BigDecimal subtotal = order.getSubtotal() != null ? order.getSubtotal() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal taxTotal = order.getTaxTotal() != null ? order.getTaxTotal() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal deliveryFee = order.getDeliveryFee() != null ? order.getDeliveryFee() : BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        BigDecimal total = order.getTotal() != null
                ? order.getTotal()
                : subtotal.add(taxTotal).add(deliveryFee).setScale(2, RoundingMode.HALF_UP);

        return OrderResponse.builder()
                .id(order.getId())
                .tenantId(tenant != null ? tenant.getId() : null)
                .tenantSlug(tenant != null ? tenant.getSlug() : null)
                .tenantName(tenant != null ? tenant.getName() : null)
                .customerId(customerId)
                .customerUserId(customerUserId)
                .customerFullName(customerFullName)
                .customerEmail(customerEmail)
                .customerPhone(customerPhone)
                .deliveryStaffId(deliveryStaff != null ? deliveryStaff.getId() : null)
                .deliveryStaffName(deliveryStaff != null ? deliveryStaff.getFullName() : null)
                .orderNumber(order.getOrderNumber())
                .billingType(order.getBillingType())
                .dni(order.getDni())
                .customerBillingName(order.getCustomerBillingName())
                .ruc(order.getRuc())
                .businessName(order.getBusinessName())
                .fiscalAddress(order.getFiscalAddress())
                .receiptNumber(order.getReceiptNumber())
                .receiptIssuedAt(order.getReceiptIssuedAt())
                .issuerRuc(order.getIssuerRuc())
                .issuerBusinessName(order.getIssuerBusinessName())
                .issuerFiscalAddress(order.getIssuerFiscalAddress())
                .deliveryType(order.getDeliveryType())
                .tableNumber(order.getTableNumber())
                .status(order.getStatus())
                .deliveryStatus(resolveDeliveryStatus(order))
                .deliveryAddress(order.getDeliveryAddress())
                .deliveryLatitude(GeoUtils.getLatitude(order.getDeliveryLocation()))
                .deliveryLongitude(GeoUtils.getLongitude(order.getDeliveryLocation()))
                .estimatedDistanceKm(order.getEstimatedDistanceKm())
                .estimatedDeliveryMinutes(order.getEstimatedDeliveryMinutes())
                .estimatedArrivalAt(order.getEstimatedArrivalAt())
                .etaMessage(resolveEtaMessage(order))
                .dispatchedAt(order.getDispatchedAt())
                .deliveredAt(order.getDeliveredAt())
                .subtotal(subtotal)
                .taxTotal(taxTotal)
                .deliveryFee(deliveryFee)
                .total(total)
                .notes(order.getNotes())
                .items(itemResponses)
                .createdAt(order.getCreatedAt())
                .updatedAt(order.getUpdatedAt())
                .build();
    }

    public static String resolveEtaMessage(Order order) {
        if (order == null || order.getDeliveryType() != DeliveryType.DELIVERY) {
            return null;
        }
        return resolveTrackingEtaMessage(order, order.getDeliveryStaff(), order.getEstimatedDeliveryMinutes());
    }

    public static String resolveTrackingEtaMessage(Order order, User driver, Integer etaMinutes) {
        if (order == null) {
            return null;
        }
        if (order.getStatus() == OrderStatus.ENTREGADO) {
            return "Tu pedido ha sido entregado";
        }
        if (order.getStatus() == OrderStatus.CANCELADO) {
            return "Tu pedido fue cancelado";
        }
        if (order.getStatus() == null) {
            return null;
        }
        return switch (order.getStatus()) {
            case PENDIENTE -> "Tu pedido está pendiente de confirmación";
            case EN_PREPARACION -> "Tu pedido se está preparando en cocina";
            case LISTO_PARA_ENTREGA -> resolveReadyForDeliveryMessage(order, driver, etaMinutes);
            case EN_CAMINO -> resolveInTransitMessage(etaMinutes);
            default -> null;
        };
    }

    private static String resolveReadyForDeliveryMessage(Order order, User driver, Integer etaMinutes) {
        DeliveryStatus deliveryStatus = resolveDeliveryStatus(order);
        if (deliveryStatus == null) {
            return "Tu pedido está listo y esperando al repartidor";
        }
        return switch (deliveryStatus) {
            case NO_REPARTO -> "Tu pedido está listo para recoger";
            case REPARTIDOR_LLEGO -> "El repartidor llegó al local y está recogiendo tu pedido";
            case EN_CAMINO -> resolveInTransitMessage(etaMinutes);
            case ESPERANDO_REPARTIDOR, PENDIENTE_ASIGNACION -> driver != null
                    ? "Tu pedido está listo, el repartidor va camino al local"
                    : "Tu pedido está listo y esperando al repartidor";
            case ENTREGADO -> "Tu pedido ha sido entregado";
        };
    }

    private static String resolveInTransitMessage(Integer etaMinutes) {
        if (etaMinutes != null && etaMinutes > 0) {
            return "Tu pedido estará en tu casa en ~" + etaMinutes + " min";
        }
        return "El repartidor está en camino a tu domicilio";
    }

    public static DeliveryStatus resolveDeliveryStatus(Order order) {
        if (order == null) {
            return null;
        }
        if (order.getDeliveryType() != null && order.getDeliveryType() != DeliveryType.DELIVERY) {
            return DeliveryStatus.NO_REPARTO;
        }
        if (order.getDeliveryStatus() != null) {
            return order.getDeliveryStatus();
        }
        if (order.getStatus() == OrderStatus.ENTREGADO) {
            return DeliveryStatus.ENTREGADO;
        }
        if (order.getStatus() == OrderStatus.EN_CAMINO) {
            return DeliveryStatus.EN_CAMINO;
        }
        if (order.getStatus() == OrderStatus.LISTO_PARA_ENTREGA) {
            return DeliveryStatus.ESPERANDO_REPARTIDOR;
        }
        return DeliveryStatus.PENDIENTE_ASIGNACION;
    }
}
