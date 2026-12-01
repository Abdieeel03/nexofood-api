package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.order.web.dto.response.DriverOrderResponse;
import lat.nexofood.api.modules.order.web.mapper.DriverOrderMapper;
import lat.nexofood.api.modules.order.web.mapper.OrderMapper;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class DriverOrderServiceImpl implements DriverOrderService {

    private static final Set<OrderStatus> DRIVER_VISIBLE_STATUSES = EnumSet.of(
            OrderStatus.EN_PREPARACION,
            OrderStatus.LISTO_PARA_ENTREGA,
            OrderStatus.EN_CAMINO,
            OrderStatus.ENTREGADO
    );

    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final DriverOrderMapper driverOrderMapper;
    private final CurrentUserProvider currentUserProvider;
    private final TenantAccessService tenantAccessService;
    private final NotificationService notificationService;

    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Autowired(required = false)
    private DeliveryTrackingService deliveryTrackingService;

    @Autowired
    public DriverOrderServiceImpl(
            OrderRepository orderRepository,
            OrderService orderService,
            DriverOrderMapper driverOrderMapper,
            CurrentUserProvider currentUserProvider,
            TenantAccessService tenantAccessService,
            @Autowired(required = false) NotificationService notificationService
    ) {
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.driverOrderMapper = driverOrderMapper;
        this.currentUserProvider = currentUserProvider;
        this.tenantAccessService = tenantAccessService;
        this.notificationService = notificationService;
    }

    public DriverOrderServiceImpl(
            OrderRepository orderRepository,
            OrderService orderService,
            DriverOrderMapper driverOrderMapper,
            CurrentUserProvider currentUserProvider,
            TenantAccessService tenantAccessService
    ) {
        this(orderRepository, orderService, driverOrderMapper, currentUserProvider, tenantAccessService, null);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DriverOrderResponse> getOrders(UUID tenantId, OrderStatus status) {
        if (currentUserProvider == null) {
            throw new BadRequestException("No se pudo identificar al repartidor autenticado");
        }
        UUID staffUserId = currentUserProvider.getCurrentUserId();
        if (staffUserId == null) {
            throw new ForbiddenException("No se pudo identificar al repartidor autenticado");
        }

        List<Order> orders;
        if (status == null) {
            orders = orderRepository.findAllByTenantIdAndDeliveryStaffIdAndStatusInOrderByCreatedAtAsc(
                    tenantId,
                    staffUserId,
                    DRIVER_VISIBLE_STATUSES
            );
        } else if (DRIVER_VISIBLE_STATUSES.contains(status)) {
            orders = orderRepository.findAllByTenantIdAndDeliveryStaffIdAndStatusOrderByCreatedAtAsc(
                    tenantId,
                    staffUserId,
                    status
            );
        } else {
            throw new BadRequestException(
                    "El filtro de estado para repartidor solo permite EN_PREPARACION, LISTO_PARA_ENTREGA, EN_CAMINO o ENTREGADO"
            );
        }

        return orders.stream()
                .map(driverOrderMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DriverOrderResponse getOrderById(UUID tenantId, UUID orderId) {
        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        validateOrderReadPermission(tenantId, order);
        return driverOrderMapper.toResponse(order);
    }

    @Override
    @Transactional
    public DriverOrderResponse updateStatus(UUID tenantId, UUID orderId, OrderStatus status) {
        if (status != OrderStatus.EN_CAMINO && status != OrderStatus.ENTREGADO) {
            throw new BadRequestException("El repartidor solo puede cambiar el estado a EN_CAMINO o ENTREGADO");
        }

        orderService.updateStatus(tenantId, orderId, status);

        Order updatedOrder = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));
        return driverOrderMapper.toResponse(updatedOrder);
    }

    @Override
    @Transactional
    public DriverOrderResponse updateDeliveryStatus(UUID tenantId, UUID orderId, DeliveryStatus targetStatus) {
        if (targetStatus == null) {
            throw new BadRequestException("El estado de delivery destino es obligatorio");
        }

        Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                .or(() -> orderRepository.findByIdAndTenantId(orderId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("Los estados de reparto solo aplican a pedidos con modalidad DELIVERY");
        }

        boolean isPrivileged = isOwnerAdminOrSuperAdmin(tenantId);
        if (!isPrivileged) {
            UUID actorUserId = currentUserProvider != null ? currentUserProvider.getCurrentUserId() : null;
            if (order.getDeliveryStaff() == null
                    || actorUserId == null
                    || !actorUserId.equals(order.getDeliveryStaff().getId())) {
                throw new ForbiddenException("Solo el repartidor asignado a este pedido puede actualizar su estado de reparto");
            }
        }

        DeliveryStatus currentDeliveryStatus = OrderMapper.resolveDeliveryStatus(order);

        switch (targetStatus) {
            case REPARTIDOR_LLEGO -> {
                if (order.getStatus() != OrderStatus.LISTO_PARA_ENTREGA) {
                    throw new BadRequestException(
                            "Solo puedes marcar llegada al local cuando el pedido está LISTO_PARA_ENTREGA"
                    );
                }
                if (currentDeliveryStatus != DeliveryStatus.ESPERANDO_REPARTIDOR
                        && currentDeliveryStatus != DeliveryStatus.PENDIENTE_ASIGNACION) {
                    throw new BadRequestException(
                            "Transición de reparto no permitida: " + currentDeliveryStatus + " → REPARTIDOR_LLEGO"
                    );
                }
                order.setDeliveryStatus(DeliveryStatus.REPARTIDOR_LLEGO);
                order.setArrivedAtStoreAt(OffsetDateTime.now());
                Order saved = orderRepository.save(order);
                if (notificationService != null) {
                    notificationService.notifyOrderStatusChanged(saved);
                }
                if (deliveryTrackingService != null) {
                    deliveryTrackingService.broadcastOrderState(saved);
                }
                if (realtimeEventPublisher != null) {
                    realtimeEventPublisher.publish(tenantId, RealtimeTopic.ORDERS, "DELIVERY_STATUS_CHANGED", saved.getId(), Map.of("deliveryType", DeliveryType.DELIVERY.name()));
                    realtimeEventPublisher.publish(tenantId, RealtimeTopic.DISPATCH, "DELIVERY_STATUS_CHANGED", saved.getId(), null);
                }
                return driverOrderMapper.toResponse(saved);
            }
            case EN_CAMINO -> {
                if (order.getStatus() != OrderStatus.LISTO_PARA_ENTREGA) {
                    throw new BadRequestException(
                            "Solo puedes recibir el pedido para salir a ruta cuando está LISTO_PARA_ENTREGA"
                    );
                }
                if (!isPrivileged && currentDeliveryStatus != DeliveryStatus.REPARTIDOR_LLEGO) {
                    throw new BadRequestException(
                            "Debes marcar primero 'Ya llegué al local' antes de confirmar 'Recibí el pedido'"
                    );
                }
                orderService.updateStatus(tenantId, orderId, OrderStatus.EN_CAMINO);
                if (realtimeEventPublisher != null) {
                    realtimeEventPublisher.publish(tenantId, RealtimeTopic.DISPATCH, "DELIVERY_STATUS_CHANGED", orderId, null);
                }
                Order updated = orderRepository.findByIdAndTenantId(orderId, tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));
                return driverOrderMapper.toResponse(updated);
            }
            case ENTREGADO -> {
                if (order.getStatus() != OrderStatus.EN_CAMINO) {
                    throw new BadRequestException(
                            "Solo puedes marcar como ENTREGADO un pedido que ya está EN_CAMINO"
                    );
                }
                orderService.updateStatus(tenantId, orderId, OrderStatus.ENTREGADO);
                if (realtimeEventPublisher != null) {
                    realtimeEventPublisher.publish(tenantId, RealtimeTopic.DISPATCH, "DELIVERY_STATUS_CHANGED", orderId, null);
                }
                Order updated = orderRepository.findByIdAndTenantId(orderId, tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));
                return driverOrderMapper.toResponse(updated);
            }
            default -> throw new BadRequestException(
                    "Estado de delivery no permitido para acción del repartidor: " + targetStatus
            );
        }
    }

    private boolean isOwnerAdminOrSuperAdmin(UUID tenantId) {
        if (tenantAccessService != null && tenantAccessService.isSuperAdmin()) {
            return true;
        }
        TenantStaffRole role = tenantAccessService != null
                ? tenantAccessService.getCurrentUserRoleInTenant(tenantId).orElse(null)
                : null;
        return role == TenantStaffRole.OWNER || role == TenantStaffRole.ADMIN;
    }

    private void validateOrderReadPermission(UUID tenantId, Order order) {
        if (isOwnerAdminOrSuperAdmin(tenantId)) {
            return;
        }

        UUID actorUserId = currentUserProvider != null ? currentUserProvider.getCurrentUserId() : null;
        if (order.getDeliveryStaff() == null
                || actorUserId == null
                || !actorUserId.equals(order.getDeliveryStaff().getId())) {
            throw new ForbiddenException("Solo el repartidor asignado a este pedido puede consultarlo");
        }
    }
}
