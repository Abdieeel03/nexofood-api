package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.notification.domain.NotificationActionStatus;
import lat.nexofood.api.modules.notification.domain.NotificationType;
import lat.nexofood.api.modules.notification.web.dto.request.InvitationActionType;
import lat.nexofood.api.modules.order.domain.DeliveryOffer;
import lat.nexofood.api.modules.order.domain.DeliveryOfferStatus;
import lat.nexofood.api.modules.order.domain.DeliveryStatus;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.DeliveryOfferRepository;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.order.web.dto.response.DeliveryOfferResponse;
import lat.nexofood.api.modules.order.web.dto.response.DispatchDriverSummaryResponse;
import lat.nexofood.api.modules.order.web.dto.response.DispatchOrderSummaryResponse;
import lat.nexofood.api.modules.order.web.dto.response.DispatchOverviewResponse;
import lat.nexofood.api.modules.order.web.dto.response.DriverAvailabilityResponse;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.order.web.mapper.OrderMapper;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantMember;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.tracking.application.service.DeliveryTrackingService;
import lat.nexofood.api.modules.tracking.domain.DeliveryTracking;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryTrackingRepository;
import org.locationtech.jts.geom.Point;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Service
public class DeliveryDispatchServiceImpl implements DeliveryDispatchService {

    private static final Set<OrderStatus> ACTIVE_DRIVER_WORKLOAD_STATUSES = EnumSet.of(
            OrderStatus.EN_PREPARACION,
            OrderStatus.LISTO_PARA_ENTREGA,
            OrderStatus.EN_CAMINO
    );

    private static final Set<OrderStatus> ACTIVE_DELIVERY_STATUSES = EnumSet.of(
            OrderStatus.PENDIENTE,
            OrderStatus.EN_PREPARACION,
            OrderStatus.LISTO_PARA_ENTREGA,
            OrderStatus.EN_CAMINO
    );

    private static final Set<OrderStatus> BUSY_DISPATCH_STATUSES = EnumSet.of(
            OrderStatus.LISTO_PARA_ENTREGA,
            OrderStatus.EN_CAMINO
    );

    private final OrderRepository orderRepository;
    private final TenantMemberRepository tenantMemberRepository;
    private final DeliveryOfferRepository deliveryOfferRepository;
    private final DeliveryTrackingRepository deliveryTrackingRepository;
    private final NotificationService notificationService;
    private final DeliveryTrackingService deliveryTrackingService;
    private final CurrentUserProvider currentUserProvider;
    private final OrderMapper orderMapper;

    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Autowired
    public DeliveryDispatchServiceImpl(
            OrderRepository orderRepository,
            TenantMemberRepository tenantMemberRepository,
            DeliveryOfferRepository deliveryOfferRepository,
            @Autowired(required = false) DeliveryTrackingRepository deliveryTrackingRepository,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) DeliveryTrackingService deliveryTrackingService,
            CurrentUserProvider currentUserProvider,
            OrderMapper orderMapper
    ) {
        this.orderRepository = orderRepository;
        this.tenantMemberRepository = tenantMemberRepository;
        this.deliveryOfferRepository = deliveryOfferRepository;
        this.deliveryTrackingRepository = deliveryTrackingRepository;
        this.notificationService = notificationService;
        this.deliveryTrackingService = deliveryTrackingService;
        this.currentUserProvider = currentUserProvider;
        this.orderMapper = orderMapper;
    }

    @Override
    @Transactional
    public void onOrderReadyForDelivery(Order order) {
        if (order == null || order.getDeliveryType() != DeliveryType.DELIVERY || order.getTenant() == null) {
            return;
        }

        if (order.getDeliveryStatus() == null || order.getDeliveryStatus() == DeliveryStatus.PENDIENTE_ASIGNACION) {
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
        }

        if (order.getDeliveryStaff() != null) {
            Order saved = orderRepository.save(order);
            notifyDriverAssigned(saved, saved.getDeliveryStaff());
            if (deliveryTrackingService != null) {
                deliveryTrackingService.broadcastOrderState(saved);
            }
            publishDispatchEvent(tenantIdOf(saved), "DISPATCH_UPDATED", saved.getId());
            return;
        }

        UUID tenantId = order.getTenant().getId();
        List<TenantMember> availableDrivers = getAvailableDrivers(tenantId);
        if (availableDrivers.isEmpty()) {
            orderRepository.save(order);
            publishDispatchEvent(tenantId, "DISPATCH_UPDATED", order.getId());
            return;
        }

        Map<UUID, Point> latestDriverLocations = resolveLatestDriverLocations(tenantId, availableDrivers);
        Point storeLocation = order.getTenant().getLocation();

        List<TenantMember> freeDrivers = new ArrayList<>();
        for (TenantMember driver : availableDrivers) {
            long busyCount = orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(
                    tenantId,
                    driver.getUser().getId(),
                    BUSY_DISPATCH_STATUSES
            );
            if (busyCount == 0) {
                freeDrivers.add(driver);
            }
        }

        if (!freeDrivers.isEmpty()) {
            freeDrivers.sort(driverDistanceComparator(storeLocation, latestDriverLocations));
            TenantMember chosen = freeDrivers.get(0);
            order.setDeliveryStaff(chosen.getUser());
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
            Order saved = orderRepository.save(order);
            cancelPendingOffersForOrder(saved.getId());
            notifyDriverAssigned(saved, chosen.getUser());
            if (deliveryTrackingService != null) {
                deliveryTrackingService.broadcastOrderState(saved);
            }
            publishDispatchEvent(tenantId, "DRIVER_ASSIGNED", saved.getId());
            publishOrderDeliveryEvent(tenantId, "DRIVER_ASSIGNED", saved.getId());
            return;
        }

        orderRepository.save(order);
        offerToNextNearestAvailableDriver(order, availableDrivers, latestDriverLocations);
        publishDispatchEvent(tenantId, "OFFER_CREATED", order.getId());
    }

    @Override
    @Transactional
    public void cancelPendingOffersForOrder(UUID orderId) {
        if (orderId == null) {
            return;
        }
        List<DeliveryOffer> pending = deliveryOfferRepository.findAllByOrderIdAndStatus(
                orderId,
                DeliveryOfferStatus.PENDING
        );
        if (pending.isEmpty()) {
            return;
        }
        OffsetDateTime now = OffsetDateTime.now();
        for (DeliveryOffer offer : pending) {
            offer.setStatus(DeliveryOfferStatus.CANCELLED);
            offer.setRespondedAt(now);
        }
        deliveryOfferRepository.saveAll(pending);
    }

    @Override
    @Transactional(readOnly = true)
    public DriverAvailabilityResponse getDriverAvailability(UUID tenantId) {
        UUID userId = requireCurrentUserId();
        TenantMember member = tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId)
                .orElseThrow(() -> new ForbiddenException("No eres miembro activo de este restaurante"));

        long activeAssignedCount = orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(
                tenantId,
                userId,
                ACTIVE_DRIVER_WORKLOAD_STATUSES
        );
        boolean available = !Boolean.FALSE.equals(member.getIsAvailable());
        return DriverAvailabilityResponse.builder()
                .isAvailable(available)
                .activeAssignedCount(activeAssignedCount)
                .canSetUnavailable(activeAssignedCount == 0)
                .build();
    }

    @Override
    @Transactional
    public DriverAvailabilityResponse updateDriverAvailability(UUID tenantId, boolean isAvailable) {
        UUID userId = requireCurrentUserId();
        TenantMember member = tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId)
                .orElseThrow(() -> new ForbiddenException("No eres miembro activo de este restaurante"));

        long activeAssignedCount = orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(
                tenantId,
                userId,
                ACTIVE_DRIVER_WORKLOAD_STATUSES
        );

        if (!isAvailable && activeAssignedCount > 0) {
            throw new BadRequestException(
                    "No puedes cambiar a No disponible mientras tengas un reparto asignado"
            );
        }

        member.setIsAvailable(isAvailable);
        tenantMemberRepository.save(member);
        publishDispatchEvent(tenantId, "DRIVER_AVAILABILITY_CHANGED", userId);

        if (!isAvailable) {
            List<DeliveryOffer> pendingForDriver = deliveryOfferRepository
                    .findAllByTenantIdAndDriverIdAndStatusOrderByCreatedAtAsc(
                            tenantId,
                            userId,
                            DeliveryOfferStatus.PENDING
                    );
            OffsetDateTime now = OffsetDateTime.now();
            for (DeliveryOffer offer : pendingForDriver) {
                offer.setStatus(DeliveryOfferStatus.CANCELLED);
                offer.setRespondedAt(now);
            }
            if (!pendingForDriver.isEmpty()) {
                deliveryOfferRepository.saveAll(pendingForDriver);
                for (DeliveryOffer offer : pendingForDriver) {
                    Order order = offer.getOrder();
                    if (order != null
                            && order.getStatus() == OrderStatus.LISTO_PARA_ENTREGA
                            && order.getDeliveryStaff() == null) {
                        offerToNextNearestAvailableDriver(order);
                    }
                }
            }
        }

        return DriverAvailabilityResponse.builder()
                .isAvailable(isAvailable)
                .activeAssignedCount(activeAssignedCount)
                .canSetUnavailable(activeAssignedCount == 0)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeliveryOfferResponse> getPendingOffersForCurrentDriver(UUID tenantId) {
        UUID userId = requireCurrentUserId();
        List<DeliveryOffer> offers = deliveryOfferRepository
                .findAllByTenantIdAndDriverIdAndStatusOrderByCreatedAtAsc(
                        tenantId,
                        userId,
                        DeliveryOfferStatus.PENDING
                );

        return offers.stream()
                .filter(offer -> offer.getOrder() != null
                        && offer.getOrder().getStatus() == OrderStatus.LISTO_PARA_ENTREGA
                        && offer.getOrder().getDeliveryStaff() == null)
                .map(this::toOfferResponse)
                .toList();
    }

    @Override
    @Transactional
    public DeliveryOfferResponse respondToOffer(UUID tenantId, UUID offerId, InvitationActionType decision) {
        UUID userId = requireCurrentUserId();
        DeliveryOffer offer = deliveryOfferRepository.findByIdAndTenantId(offerId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Solicitud de reparto no encontrada"));

        if (offer.getDriver() == null || !userId.equals(offer.getDriver().getId())) {
            throw new ForbiddenException("Solo el repartidor destinatario puede responder esta solicitud");
        }
        if (offer.getStatus() != DeliveryOfferStatus.PENDING) {
            throw new BadRequestException("Esta solicitud ya fue respondida o cancelada");
        }

        Order order = orderRepository.findByIdAndTenantIdForUpdate(offer.getOrder().getId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada"));

        OffsetDateTime now = OffsetDateTime.now();
        if (order.getDeliveryType() != DeliveryType.DELIVERY
                || order.getStatus() != OrderStatus.LISTO_PARA_ENTREGA
                || order.getDeliveryStaff() != null) {
            offer.setStatus(DeliveryOfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            deliveryOfferRepository.save(offer);
            throw new BadRequestException("Este pedido ya fue asignado o dejó de estar disponible para reparto");
        }

        if (decision == InvitationActionType.ACCEPT) {
            TenantMember member = tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, userId)
                    .orElseThrow(() -> new ForbiddenException("No eres miembro activo de este restaurante"));
            if (Boolean.FALSE.equals(member.getIsAvailable())) {
                throw new BadRequestException("Debes estar en estado Disponible para aceptar un pedido en cola");
            }

            offer.setStatus(DeliveryOfferStatus.ACCEPTED);
            offer.setRespondedAt(now);
            DeliveryOffer savedOffer = deliveryOfferRepository.save(offer);

            order.setDeliveryStaff(offer.getDriver());
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
            Order savedOrder = orderRepository.save(order);

            cancelPendingOffersForOrder(savedOrder.getId());
            notifyDriverAssigned(savedOrder, offer.getDriver());
            if (deliveryTrackingService != null) {
                deliveryTrackingService.broadcastOrderState(savedOrder);
            }
            publishDispatchEvent(tenantId, "OFFER_ACCEPTED", savedOrder.getId());
            publishOrderDeliveryEvent(tenantId, "DRIVER_ASSIGNED", savedOrder.getId());
            return toOfferResponse(savedOffer);
        }

        offer.setStatus(DeliveryOfferStatus.REJECTED);
        offer.setRespondedAt(now);
        DeliveryOffer savedOffer = deliveryOfferRepository.save(offer);

        offerToNextNearestAvailableDriver(order);
        publishDispatchEvent(tenantId, "OFFER_REJECTED", order.getId());
        return toOfferResponse(savedOffer);
    }

    @Override
    @Transactional(readOnly = true)
    public DispatchOverviewResponse getDispatchOverview(UUID tenantId) {
        List<TenantMember> allDrivers = tenantMemberRepository
                .findAllByTenantIdAndRole(tenantId, TenantStaffRole.REPARTIDOR)
                .stream()
                .filter(m -> Boolean.TRUE.equals(m.getIsActive()))
                .toList();

        List<Order> deliveryOrders = orderRepository
                .findAllByTenantIdAndDeliveryTypeAndStatusInOrderByCreatedAtAsc(
                        tenantId,
                        DeliveryType.DELIVERY,
                        ACTIVE_DELIVERY_STATUSES
                );

        List<DeliveryOffer> pendingTenantOffers = deliveryOfferRepository
                .findAllByTenantIdAndStatus(tenantId, DeliveryOfferStatus.PENDING);

        Map<UUID, DeliveryOffer> pendingOfferByOrderId = new HashMap<>();
        Map<UUID, Integer> pendingCountByDriverId = new HashMap<>();
        for (DeliveryOffer offer : pendingTenantOffers) {
            if (offer.getOrder() != null) {
                pendingOfferByOrderId.putIfAbsent(offer.getOrder().getId(), offer);
            }
            if (offer.getDriver() != null) {
                pendingCountByDriverId.merge(offer.getDriver().getId(), 1, Integer::sum);
            }
        }

        Map<UUID, Integer> rejectedCountByOrderId = new HashMap<>();
        for (Order order : deliveryOrders) {
            if (order.getDeliveryStaff() == null) {
                int rejected = (int) deliveryOfferRepository.findAllByOrderId(order.getId()).stream()
                        .filter(o -> o.getStatus() == DeliveryOfferStatus.REJECTED)
                        .count();
                rejectedCountByOrderId.put(order.getId(), rejected);
            }
        }

        Map<UUID, List<DispatchOrderSummaryResponse>> ordersByDriverId = new LinkedHashMap<>();
        List<DispatchOrderSummaryResponse> unassignedOrders = new ArrayList<>();
        List<DispatchOrderSummaryResponse> activeDeliveries = new ArrayList<>();

        for (Order order : deliveryOrders) {
            DeliveryOffer pendingOffer = pendingOfferByOrderId.get(order.getId());
            int rejectedCount = rejectedCountByOrderId.getOrDefault(order.getId(), 0);
            DispatchOrderSummaryResponse summary = toOrderSummary(order, pendingOffer, rejectedCount);

            if (order.getDeliveryStaff() == null) {
                unassignedOrders.add(summary);
            } else {
                activeDeliveries.add(summary);
                ordersByDriverId
                        .computeIfAbsent(order.getDeliveryStaff().getId(), ignored -> new ArrayList<>())
                        .add(summary);
            }
        }

        Map<UUID, Point> latestDriverLocations = resolveLatestDriverLocations(tenantId, allDrivers);
        List<DispatchDriverSummaryResponse> driverSummaries = new ArrayList<>();
        for (TenantMember member : allDrivers) {
            User driverUser = member.getUser();
            UUID driverId = driverUser.getId();
            Point driverLoc = latestDriverLocations.get(driverId);
            Point storeLoc = member.getTenant() != null ? member.getTenant().getLocation() : null;
            Double distKm = (driverLoc != null && storeLoc != null)
                    ? BigDecimal.valueOf(GeoUtils.calculateDistanceKm(driverLoc, storeLoc))
                            .setScale(2, RoundingMode.HALF_UP)
                            .doubleValue()
                    : null;

            List<DispatchOrderSummaryResponse> assigned = ordersByDriverId.getOrDefault(driverId, List.of());
            driverSummaries.add(DispatchDriverSummaryResponse.builder()
                    .userId(driverId)
                    .fullName(driverUser.getFullName())
                    .email(driverUser.getEmail())
                    .phone(driverUser.getPhone())
                    .isAvailable(!Boolean.FALSE.equals(member.getIsAvailable()))
                    .hasLocation(driverLoc != null)
                    .distanceToStoreKm(distKm)
                    .lastLocationAt(member.getLastLocationAt())
                    .activeOrderCount(assigned.size())
                    .pendingOfferCount(pendingCountByDriverId.getOrDefault(driverId, 0))
                    .assignedOrders(assigned)
                    .build());
        }

        return DispatchOverviewResponse.builder()
                .drivers(driverSummaries)
                .unassignedOrders(unassignedOrders)
                .activeDeliveries(activeDeliveries)
                .build();
    }

    @Override
    @Transactional
    public OrderResponse reassignOrderDriver(UUID tenantId, UUID orderId, UUID driverUserId) {
        Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                .or(() -> orderRepository.findByIdAndTenantId(orderId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("Solo se puede gestionar el reparto en pedidos con modalidad DELIVERY");
        }
        if (order.getStatus() == OrderStatus.ENTREGADO || order.getStatus() == OrderStatus.CANCELADO) {
            throw new BadRequestException("No se puede reasignar un pedido finalizado o cancelado");
        }

        cancelPendingOffersForOrder(order.getId());

        if (driverUserId == null) {
            order.setDeliveryStaff(null);
            if (order.getStatus() == OrderStatus.EN_CAMINO) {
                order.setStatus(OrderStatus.LISTO_PARA_ENTREGA);
                order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
                order.setDispatchedAt(null);
                if (deliveryTrackingService != null) {
                    deliveryTrackingService.onOrderClosed(order);
                }
            } else if (order.getStatus() == OrderStatus.LISTO_PARA_ENTREGA) {
                order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
                order.setArrivedAtStoreAt(null);
            } else {
                order.setDeliveryStatus(DeliveryStatus.PENDIENTE_ASIGNACION);
            }
            Order saved = orderRepository.save(order);
            if (saved.getStatus() != OrderStatus.EN_CAMINO && deliveryTrackingService != null) {
                deliveryTrackingService.broadcastOrderState(saved);
            }
            publishDispatchEvent(tenantId, "DRIVER_UNASSIGNED", saved.getId());
            publishOrderDeliveryEvent(tenantId, "DRIVER_UNASSIGNED", saved.getId());
            return orderMapper.toResponse(saved);
        }

        TenantMember staffMember = tenantMemberRepository
                .findByTenantIdAndUserIdAndIsActiveTrue(tenantId, driverUserId)
                .orElseThrow(() -> new BadRequestException(
                        "El usuario indicado no es un miembro activo de este restaurante"
                ));

        if (staffMember.getRole() != TenantStaffRole.REPARTIDOR) {
            throw new BadRequestException("El miembro seleccionado no tiene el rol de REPARTIDOR en este restaurante");
        }

        order.setDeliveryStaff(staffMember.getUser());
        if (order.getStatus() == OrderStatus.LISTO_PARA_ENTREGA) {
            order.setDeliveryStatus(DeliveryStatus.ESPERANDO_REPARTIDOR);
            order.setArrivedAtStoreAt(null);
        } else if (order.getStatus() == OrderStatus.EN_CAMINO) {
            order.setDeliveryStatus(DeliveryStatus.EN_CAMINO);
        }

        Order saved = orderRepository.save(order);
        if (saved.getStatus() == OrderStatus.EN_CAMINO && deliveryTrackingService != null) {
            deliveryTrackingService.onOrderDispatched(saved);
        } else if (deliveryTrackingService != null) {
            deliveryTrackingService.broadcastOrderState(saved);
        }
        notifyDriverAssigned(saved, staffMember.getUser());
        publishDispatchEvent(tenantId, "DRIVER_REASSIGNED", saved.getId());
        publishOrderDeliveryEvent(tenantId, "DRIVER_REASSIGNED", saved.getId());
        return orderMapper.toResponse(saved);
    }

    @Override
    @Transactional
    public OrderResponse triggerAutoDispatch(UUID tenantId, UUID orderId) {
        Order order = orderRepository.findByIdAndTenantIdForUpdate(orderId, tenantId)
                .or(() -> orderRepository.findByIdAndTenantId(orderId, tenantId))
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("Solo los pedidos DELIVERY admiten despacho automático");
        }
        if (order.getStatus() != OrderStatus.LISTO_PARA_ENTREGA) {
            throw new BadRequestException("El pedido debe estar en estado LISTO_PARA_ENTREGA para despacharse");
        }
        if (order.getDeliveryStaff() != null) {
            throw new BadRequestException("El pedido ya tiene un repartidor asignado. Libéralo primero si deseas reasignarlo.");
        }

        List<DeliveryOffer> oldOffers = deliveryOfferRepository.findAllByOrderId(order.getId());
        OffsetDateTime now = OffsetDateTime.now();
        boolean changed = false;
        for (DeliveryOffer old : oldOffers) {
            if (old.getStatus() == DeliveryOfferStatus.PENDING || old.getStatus() == DeliveryOfferStatus.REJECTED) {
                old.setStatus(DeliveryOfferStatus.CANCELLED);
                if (old.getRespondedAt() == null) {
                    old.setRespondedAt(now);
                }
                changed = true;
            }
        }
        if (changed) {
            deliveryOfferRepository.saveAll(oldOffers);
        }

        onOrderReadyForDelivery(order);
        Order refreshed = orderRepository.findByIdAndTenantId(orderId, tenantId).orElse(order);
        return orderMapper.toResponse(refreshed);
    }

    private void offerToNextNearestAvailableDriver(Order order) {
        if (order == null || order.getTenant() == null) {
            return;
        }
        UUID tenantId = order.getTenant().getId();
        List<TenantMember> availableDrivers = getAvailableDrivers(tenantId);
        if (availableDrivers.isEmpty()) {
            return;
        }
        Map<UUID, Point> latestDriverLocations = resolveLatestDriverLocations(tenantId, availableDrivers);
        offerToNextNearestAvailableDriver(order, availableDrivers, latestDriverLocations);
    }

    private void offerToNextNearestAvailableDriver(
            Order order,
            List<TenantMember> availableDrivers,
            Map<UUID, Point> latestDriverLocations
    ) {
        UUID tenantId = order.getTenant().getId();
        Point storeLocation = order.getTenant().getLocation();

        List<TenantMember> eligible = new ArrayList<>();
        Map<UUID, Long> workloadMap = new HashMap<>();

        for (TenantMember candidate : availableDrivers) {
            UUID driverId = candidate.getUser().getId();
            boolean alreadyOffered = deliveryOfferRepository.existsByOrderIdAndDriverIdAndStatusIn(
                    order.getId(),
                    driverId,
                    EnumSet.of(DeliveryOfferStatus.PENDING, DeliveryOfferStatus.REJECTED)
            );
            if (!alreadyOffered) {
                eligible.add(candidate);
                long activeCount = orderRepository.countByTenantIdAndDeliveryStaffIdAndStatusIn(
                        tenantId,
                        driverId,
                        BUSY_DISPATCH_STATUSES
                );
                workloadMap.put(driverId, activeCount);
            }
        }

        if (eligible.isEmpty()) {
            return;
        }

        eligible.sort(
                driverDistanceComparator(storeLocation, latestDriverLocations)
                        .thenComparingLong(m -> workloadMap.getOrDefault(m.getUser().getId(), 0L))
        );

        TenantMember nextDriver = eligible.get(0);
        Point driverLocation = latestDriverLocations.get(nextDriver.getUser().getId());
        BigDecimal distKm = (storeLocation != null && driverLocation != null)
                ? BigDecimal.valueOf(GeoUtils.calculateDistanceKm(driverLocation, storeLocation))
                        .setScale(2, RoundingMode.HALF_UP)
                : null;

        DeliveryOffer offer = DeliveryOffer.builder()
                .tenant(order.getTenant())
                .order(order)
                .driver(nextDriver.getUser())
                .status(DeliveryOfferStatus.PENDING)
                .distanceToStoreKm(distKm)
                .build();
        DeliveryOffer savedOffer = deliveryOfferRepository.save(offer);

        if (notificationService != null) {
            String title = "Nuevo pedido en cola #" + order.getOrderNumber();
            String message = String.format(
                    "Pedido #%s listo en %s para entregar en %s. ¿Deseas ponerlo en tu cola?",
                    order.getOrderNumber(),
                    order.getTenant().getName(),
                    order.getDeliveryAddress() != null ? order.getDeliveryAddress() : "dirección del cliente"
            );
            Map<String, Object> metadata = new HashMap<>();
            metadata.put("offerId", savedOffer.getId().toString());
            metadata.put("orderId", order.getId().toString());
            metadata.put("orderNumber", order.getOrderNumber());
            metadata.put("tenantId", tenantId.toString());
            if (distKm != null) {
                metadata.put("distanceToStoreKm", distKm);
            }
            notificationService.createNotification(
                    nextDriver.getUser(),
                    order.getTenant(),
                    NotificationType.DELIVERY_QUEUE_OFFER,
                    title,
                    message,
                    false,
                    NotificationActionStatus.NONE,
                    savedOffer.getId(),
                    "delivery_offer:" + savedOffer.getId(),
                    metadata
            );
        }
    }

    private void notifyDriverAssigned(Order order, User driver) {
        if (notificationService == null || order == null || driver == null || order.getTenant() == null) {
            return;
        }
        String title = "Pedido #" + order.getOrderNumber() + " asignado";
        String message = String.format(
                "Tienes asignado el pedido #%s para recoger en %s.",
                order.getOrderNumber(),
                order.getTenant().getName()
        );
        Map<String, Object> metadata = Map.of(
                "orderId", order.getId().toString(),
                "orderNumber", order.getOrderNumber(),
                "tenantId", order.getTenant().getId().toString()
        );
        notificationService.createNotification(
                driver,
                order.getTenant(),
                NotificationType.DELIVERY_ASSIGNED,
                title,
                message,
                false,
                NotificationActionStatus.NONE,
                order.getId(),
                "delivery_assigned:" + order.getId() + ":" + driver.getId(),
                metadata
        );
    }

    private List<TenantMember> getAvailableDrivers(UUID tenantId) {
        return tenantMemberRepository.findAllByTenantIdAndRole(tenantId, TenantStaffRole.REPARTIDOR)
                .stream()
                .filter(m -> Boolean.TRUE.equals(m.getIsActive()) && !Boolean.FALSE.equals(m.getIsAvailable()))
                .toList();
    }

    private Map<UUID, Point> resolveLatestDriverLocations(UUID tenantId, List<TenantMember> drivers) {
        Map<UUID, Point> locations = new HashMap<>();
        if (deliveryTrackingRepository != null) {
            List<DeliveryTracking> activeTrackings =
                    deliveryTrackingRepository.findAllByTenantIdAndIsActiveTrueOrderByUpdatedAtDesc(tenantId);
            for (DeliveryTracking tracking : activeTrackings) {
                if (tracking.getDriver() != null && tracking.getLocation() != null) {
                    locations.putIfAbsent(tracking.getDriver().getId(), tracking.getLocation());
                }
            }
        }
        for (TenantMember driver : drivers) {
            if (driver.getUser() != null && driver.getLastKnownLocation() != null) {
                locations.putIfAbsent(driver.getUser().getId(), driver.getLastKnownLocation());
            }
        }
        return locations;
    }

    private Comparator<TenantMember> driverDistanceComparator(
            Point storeLocation,
            Map<UUID, Point> driverLocations
    ) {
        return (a, b) -> {
            Double distA = computeDistance(storeLocation, driverLocations.get(a.getUser().getId()));
            Double distB = computeDistance(storeLocation, driverLocations.get(b.getUser().getId()));
            if (distA == null && distB == null) {
                OffsetDateTime createdA = a.getCreatedAt();
                OffsetDateTime createdB = b.getCreatedAt();
                if (createdA == null && createdB == null) return 0;
                if (createdA == null) return 1;
                if (createdB == null) return -1;
                return createdA.compareTo(createdB);
            }
            if (distA == null) return 1;
            if (distB == null) return -1;
            return Double.compare(distA, distB);
        };
    }

    private Double computeDistance(Point storeLocation, Point driverLocation) {
        if (storeLocation == null || driverLocation == null) {
            return null;
        }
        return GeoUtils.calculateDistanceKm(driverLocation, storeLocation);
    }

    private UUID requireCurrentUserId() {
        if (currentUserProvider == null) {
            throw new BadRequestException("No se pudo identificar al usuario autenticado");
        }
        UUID userId = currentUserProvider.getCurrentUserId();
        if (userId == null) {
            throw new ForbiddenException("No se pudo identificar al usuario autenticado");
        }
        return userId;
    }

    private DeliveryOfferResponse toOfferResponse(DeliveryOffer offer) {
        Order order = offer.getOrder();
        Tenant tenant = offer.getTenant();
        User driver = offer.getDriver();
        return DeliveryOfferResponse.builder()
                .id(offer.getId())
                .orderId(order != null ? order.getId() : null)
                .orderNumber(order != null ? order.getOrderNumber() : null)
                .driverId(driver != null ? driver.getId() : null)
                .driverName(driver != null ? driver.getFullName() : null)
                .status(offer.getStatus())
                .distanceToStoreKm(offer.getDistanceToStoreKm())
                .pickupStoreName(tenant != null ? tenant.getName() : null)
                .pickupAddress(tenant != null ? tenant.getAddress() : null)
                .deliveryAddress(order != null ? order.getDeliveryAddress() : null)
                .estimatedDistanceKm(order != null ? order.getEstimatedDistanceKm() : null)
                .estimatedDeliveryMinutes(order != null ? order.getEstimatedDeliveryMinutes() : null)
                .createdAt(offer.getCreatedAt())
                .respondedAt(offer.getRespondedAt())
                .build();
    }

    private DispatchOrderSummaryResponse toOrderSummary(
            Order order,
            DeliveryOffer pendingOffer,
            int rejectedOfferCount
    ) {
        String customerName = null;
        String customerPhone = null;
        TenantCustomer customer = order.getCustomer();
        if (customer != null && customer.getUser() != null) {
            customerName = customer.getUser().getFullName();
            customerPhone = customer.getUser().getPhone();
        }
        User assigned = order.getDeliveryStaff();
        User offerDriver = pendingOffer != null ? pendingOffer.getDriver() : null;

        return DispatchOrderSummaryResponse.builder()
                .id(order.getId())
                .orderNumber(order.getOrderNumber())
                .status(order.getStatus())
                .deliveryStatus(OrderMapper.resolveDeliveryStatus(order))
                .customerFullName(customerName)
                .customerPhone(customerPhone)
                .deliveryAddress(order.getDeliveryAddress())
                .deliveryStaffId(assigned != null ? assigned.getId() : null)
                .deliveryStaffName(assigned != null ? assigned.getFullName() : null)
                .pendingOfferDriverId(offerDriver != null ? offerDriver.getId() : null)
                .pendingOfferDriverName(offerDriver != null ? offerDriver.getFullName() : null)
                .rejectedOfferCount(rejectedOfferCount)
                .estimatedDistanceKm(order.getEstimatedDistanceKm())
                .estimatedDeliveryMinutes(order.getEstimatedDeliveryMinutes())
                .createdAt(order.getCreatedAt())
                .arrivedAtStoreAt(order.getArrivedAtStoreAt())
                .dispatchedAt(order.getDispatchedAt())
                .build();
    }

    private UUID tenantIdOf(Order order) {
        return order != null && order.getTenant() != null ? order.getTenant().getId() : null;
    }

    private void publishDispatchEvent(UUID tenantId, String action, UUID entityId) {
        if (realtimeEventPublisher != null && tenantId != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.DISPATCH, action, entityId, null);
        }
    }

    private void publishOrderDeliveryEvent(UUID tenantId, String action, UUID orderId) {
        if (realtimeEventPublisher != null && tenantId != null) {
            realtimeEventPublisher.publish(
                    tenantId,
                    RealtimeTopic.ORDERS,
                    action,
                    orderId,
                    Map.of("deliveryType", DeliveryType.DELIVERY.name())
            );
        }
    }
}
