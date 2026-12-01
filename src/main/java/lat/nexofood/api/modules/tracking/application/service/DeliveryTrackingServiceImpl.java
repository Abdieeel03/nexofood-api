package lat.nexofood.api.modules.tracking.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.exception.UnauthorizedException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.common.util.DeliveryFeeCalculator;
import lat.nexofood.api.common.util.GeoUtils;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.infrastructure.repository.OrderRepository;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.application.service.customer.CurrentCustomerResolver;
import lat.nexofood.api.modules.store.application.service.delivery.DeliveryPriceQuote;
import lat.nexofood.api.modules.store.application.service.delivery.DeliveryPricingService;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantMemberRepository;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.tracking.application.config.TrackingProperties;
import lat.nexofood.api.modules.tracking.domain.DeliveryLocationHistory;
import lat.nexofood.api.modules.tracking.domain.DeliveryTracking;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryLocationHistoryRepository;
import lat.nexofood.api.modules.tracking.infrastructure.repository.DeliveryTrackingRepository;
import lat.nexofood.api.modules.tracking.web.dto.request.DriverLocationUpdateRequest;
import lat.nexofood.api.modules.tracking.web.dto.request.TrackingWebhookLocationRequest;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryEstimateResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.TrackingStreamTicketResponse;
import lat.nexofood.api.modules.tracking.web.mapper.DeliveryTrackingMapper;
import org.locationtech.jts.geom.Point;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class DeliveryTrackingServiceImpl implements DeliveryTrackingService {

    private final DeliveryTrackingRepository trackingRepository;
    private final DeliveryLocationHistoryRepository historyRepository;
    private final OrderRepository orderRepository;
    private final TenantRepository tenantRepository;
    private final EtaProvider etaProvider;

    @Autowired(required = false)
    private DeliveryFeeCalculator deliveryFeeCalculator = new DeliveryFeeCalculator();
    @Autowired(required = false)
    private DeliveryPricingService deliveryPricingService;
    private final TrackingProperties properties;
    private final DeliveryTrackingMapper trackingMapper;
    private final CurrentUserProvider currentUserProvider;
    private final TenantAccessService tenantAccessService;
    private final CurrentCustomerResolver currentCustomerResolver;
    private final TrackingSseService trackingSseService;
    private final TrackingStreamTicketService trackingStreamTicketService;

    @Autowired(required = false)
    private TenantMemberRepository tenantMemberRepository;
    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Value("${app.tracking.webhook.secret:dev-tracking-webhook-secret}")
    private String webhookSecret = "dev-tracking-webhook-secret";

    private static final double SYNTHETIC_SEED_MATCH_KM = 0.01;
    private static final int MAX_PENDING_JUMP_CANDIDATES = 500;

    private final Map<UUID, PendingJumpCandidate> pendingJumpCandidates = new ConcurrentHashMap<>();

    private record PendingJumpCandidate(Point location, OffsetDateTime recordedAt) {}

    public DeliveryTrackingServiceImpl(
            DeliveryTrackingRepository trackingRepository,
            DeliveryLocationHistoryRepository historyRepository,
            OrderRepository orderRepository,
            TenantRepository tenantRepository,
            EtaProvider etaProvider,
            TrackingProperties properties,
            DeliveryTrackingMapper trackingMapper,
            CurrentUserProvider currentUserProvider,
            TenantAccessService tenantAccessService,
            CurrentCustomerResolver currentCustomerResolver
    ) {
        this(
                trackingRepository,
                historyRepository,
                orderRepository,
                tenantRepository,
                etaProvider,
                properties,
                trackingMapper,
                currentUserProvider,
                tenantAccessService,
                currentCustomerResolver,
                null,
                null
        );
    }

    @Autowired
    public DeliveryTrackingServiceImpl(
            DeliveryTrackingRepository trackingRepository,
            DeliveryLocationHistoryRepository historyRepository,
            OrderRepository orderRepository,
            TenantRepository tenantRepository,
            EtaProvider etaProvider,
            TrackingProperties properties,
            DeliveryTrackingMapper trackingMapper,
            CurrentUserProvider currentUserProvider,
            TenantAccessService tenantAccessService,
            CurrentCustomerResolver currentCustomerResolver,
            @Autowired(required = false) TrackingSseService trackingSseService,
            @Autowired(required = false) TrackingStreamTicketService trackingStreamTicketService
    ) {
        this.trackingRepository = trackingRepository;
        this.historyRepository = historyRepository;
        this.orderRepository = orderRepository;
        this.tenantRepository = tenantRepository;
        this.etaProvider = etaProvider != null ? etaProvider : new HaversineEtaProvider(properties, trackingRepository);
        this.properties = properties != null ? properties : new TrackingProperties();
        this.trackingMapper = trackingMapper != null ? trackingMapper : new DeliveryTrackingMapper(this.properties);
        this.currentUserProvider = currentUserProvider;
        this.tenantAccessService = tenantAccessService;
        this.currentCustomerResolver = currentCustomerResolver;
        this.trackingSseService = trackingSseService;
        this.trackingStreamTicketService = trackingStreamTicketService;
    }

    @Override
    @Transactional
    public DeliveryTrackingResponse updateDriverLocation(
            UUID tenantId,
            UUID orderId,
            DriverLocationUpdateRequest request
    ) {
        if (request == null) {
            throw new BadRequestException("Los datos de ubicación son obligatorios");
        }
        Order order = loadActiveDeliveryOrderForTracking(tenantId, orderId);
        validateDriverPermission(tenantId, order);
        return applyDriverLocationUpdate(order, request);
    }

    @Override
    @Transactional
    public DeliveryTrackingResponse updateDriverLocationFromWebhook(
            TrackingWebhookLocationRequest request,
            String trackingSecret
    ) {
        if (request == null) {
            throw new BadRequestException("Los datos de ubicación son obligatorios");
        }

        boolean authenticatedBySecret = isValidWebhookSecret(trackingSecret);
        if (!authenticatedBySecret) {
            if (trackingSecret != null && !trackingSecret.isBlank()) {
                throw new UnauthorizedException("No autorizado: X-Tracking-Secret inválido");
            }
            boolean authenticatedByJwt = currentUserProvider != null
                    && currentUserProvider.getCurrentEmailOptional().isPresent();
            if (!authenticatedByJwt) {
                throw new UnauthorizedException("No autorizado: se requiere X-Tracking-Secret válido o Bearer JWT");
            }
        }

        Order order = loadActiveDeliveryOrderForTracking(request.tenantId(), request.orderId());
        if (request.driverId() != null && !request.driverId().equals(order.getDeliveryStaff().getId())) {
            throw new ForbiddenException("El repartidor especificado no corresponde al asignado al pedido");
        }
        if (!authenticatedBySecret) {
            validateDriverPermission(request.tenantId(), order);
        }

        DriverLocationUpdateRequest locationRequest = DriverLocationUpdateRequest.builder()
                .latitude(request.latitude())
                .longitude(request.longitude())
                .heading(request.heading())
                .speedKmh(request.speedKmh())
                .accuracyM(request.accuracyM())
                .build();

        return applyDriverLocationUpdate(order, locationRequest);
    }

    private Order loadActiveDeliveryOrderForTracking(UUID tenantId, UUID orderId) {
        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("El rastreo GPS solo aplica para pedidos con modalidad DELIVERY");
        }
        if (order.getStatus() != OrderStatus.EN_CAMINO) {
            throw new BadRequestException(
                    "Solo se puede reportar ubicación en tiempo real cuando el pedido se encuentra EN_CAMINO (estado actual: "
                            + order.getStatus() + ")"
            );
        }
        if (order.getDeliveryStaff() == null) {
            throw new BadRequestException("El pedido aún no tiene un repartidor asignado");
        }
        return order;
    }

    private DeliveryTrackingResponse applyDriverLocationUpdate(Order order, DriverLocationUpdateRequest request) {
        UUID tenantId = order.getTenant().getId();
        UUID orderId = order.getId();
        Point currentPoint = GeoUtils.createPoint(request.latitude(), request.longitude());

        OffsetDateTime now = OffsetDateTime.now();
        DeliveryTracking existing = trackingRepository.findByOrderIdAndTenantId(orderId, tenantId).orElse(null);

        if (isCoarseReading(request.accuracyM())) {
            // Lectura demasiado imprecisa (torre celular/IP): ignoramos suavemente para no envenenar el ancla ni generar errores en UI
            return trackingMapper.toResponse(order, existing, Collections.emptyList(), true, true);
        }

        if (existing != null && existing.getRecordedAt() != null) {
            long elapsedSeconds = Duration.between(existing.getRecordedAt(), now).getSeconds();
            if (elapsedSeconds >= 0 && elapsedSeconds < properties.getMinPingIntervalSeconds()) {
                // Throttling suave: no se escribe en base de datos si el ping llega antes del intervalo mínimo
                return trackingMapper.toResponse(order, existing, Collections.emptyList(), true, true);
            }

            if (isDegradedAccuracyRegression(existing, request.accuracyM(), elapsedSeconds)) {
                // Evita que una lectura degradada sobrescriba una posición GPS precisa reciente y provoque deriva en el mapa
                return trackingMapper.toResponse(order, existing, Collections.emptyList(), true, true);
            }

            if (existing.getLocation() != null && elapsedSeconds > 0 && !isSyntheticInitialSeed(order, existing)) {
                double jumpKm = GeoUtils.calculateDistanceKm(existing.getLocation(), currentPoint);
                double existingAccKm = existing.getAccuracyM() != null ? existing.getAccuracyM() / 1000.0 : 0.0;
                double currentAccKm = request.accuracyM() != null ? request.accuracyM() / 1000.0 : 0.0;
                double effectiveJumpKm = Math.max(0.0, jumpKm - existingAccKm - currentAccKm);
                double impliedSpeedKmh = (effectiveJumpKm / elapsedSeconds) * 3600.0;

                boolean dramaticAccuracyImprovement = existing.getAccuracyM() != null
                        && request.accuracyM() != null
                        && existing.getAccuracyM() > properties.getMaxAcceptableAccuracyM()
                        && request.accuracyM() <= properties.getPreciseAccuracyThresholdM();

                // Solo rechazamos si el salto efectivo supera 0.25 km (para tolerar jitter GPS en reposo) y excede la velocidad máxima
                if (!dramaticAccuracyImprovement
                        && effectiveJumpKm > 0.25
                        && impliedSpeedKmh > properties.getMaxPlausibleSpeedKmh()) {
                    boolean accurateCandidate = request.accuracyM() == null
                            || request.accuracyM() <= properties.getDegradedAccuracyThresholdM();
                    if (accurateCandidate && isConfirmedJumpRecovery(orderId, currentPoint, now)) {
                        pendingJumpCandidates.remove(orderId);
                    } else {
                        if (accurateCandidate) {
                            recordJumpCandidate(orderId, currentPoint, now);
                        }
                        throw new BadRequestException(String.format(
                                "Coordenadas GPS rechazadas por salto inverosímil (%.2f km en %d s ≈ %.0f km/h)",
                                jumpKm, elapsedSeconds, impliedSpeedKmh
                        ));
                    }
                }
            }
        }

        pendingJumpCandidates.remove(orderId);

        BigDecimal remainingDistanceKm = order.getEstimatedDistanceKm();
        Integer etaMinutes = order.getEstimatedDeliveryMinutes();

        if (order.getDeliveryLocation() != null) {
            EtaEstimate estimate = etaProvider.estimateRemainingFromDriver(
                    currentPoint,
                    order.getDeliveryLocation(),
                    request.speedKmh()
            );
            remainingDistanceKm = estimate.estimatedRouteDistanceKm();
            etaMinutes = estimate.estimatedMinutes();

            order.setEstimatedDistanceKm(remainingDistanceKm);
            order.setEstimatedDeliveryMinutes(etaMinutes);
            order.setEstimatedArrivalAt(estimate.estimatedArrivalAt());
            orderRepository.save(order);
        }

        User driver = order.getDeliveryStaff();
        DeliveryTracking tracking = existing != null
                ? existing
                : DeliveryTracking.builder()
                        .order(order)
                        .tenant(order.getTenant())
                        .build();

        tracking.setDriver(driver);
        tracking.setLocation(currentPoint);
        tracking.setHeading(request.heading());
        tracking.setSpeedKmh(request.speedKmh());
        tracking.setAccuracyM(request.accuracyM());
        tracking.setRemainingDistanceKm(remainingDistanceKm);
        tracking.setEtaMinutes(etaMinutes);
        tracking.setIsActive(true);
        tracking.setRecordedAt(now);
        tracking.setUpdatedAt(now);

        DeliveryTracking savedTracking = trackingRepository.save(tracking);

        if (tenantMemberRepository != null && driver != null) {
            tenantMemberRepository.findByTenantIdAndUserIdAndIsActiveTrue(tenantId, driver.getId())
                    .ifPresent(member -> {
                        member.setLastKnownLocation(currentPoint);
                        member.setLastLocationAt(now);
                        tenantMemberRepository.save(member);
                    });
        }

        DeliveryLocationHistory historyEntry = DeliveryLocationHistory.builder()
                .order(order)
                .tenant(order.getTenant())
                .driver(driver)
                .location(currentPoint)
                .heading(request.heading())
                .speedKmh(request.speedKmh())
                .accuracyM(request.accuracyM())
                .recordedAt(now)
                .build();
        historyRepository.save(historyEntry);

        DeliveryTrackingResponse response = trackingMapper.toResponse(
                order, savedTracking, Collections.emptyList(), true, false
        );
        broadcastIfAvailable(tenantId, orderId, response);
        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.TRACKING, "TRACKING_UPDATED", orderId, null);
        }
        return response;
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryTrackingResponse getOrderTrackingForStaff(
            UUID tenantId,
            UUID orderId,
            boolean includeHistory
    ) {
        Order order = loadDeliveryOrder(tenantId, orderId);
        return mapStaffTrackingResponse(tenantId, orderId, order, includeHistory);
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryTrackingResponse getOrderTrackingForDriver(
            UUID tenantId,
            UUID orderId,
            boolean includeHistory
    ) {
        Order order = loadDeliveryOrder(tenantId, orderId);
        validateDriverPermission(tenantId, order);
        return mapStaffTrackingResponse(tenantId, orderId, order, includeHistory);
    }

    private Order loadDeliveryOrder(UUID tenantId, UUID orderId) {
        Order order = orderRepository.findByIdAndTenantId(orderId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Orden no encontrada con ID: " + orderId));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("Este pedido no es de modalidad DELIVERY");
        }
        return order;
    }

    private DeliveryTrackingResponse mapStaffTrackingResponse(
            UUID tenantId,
            UUID orderId,
            Order order,
            boolean includeHistory
    ) {
        DeliveryTracking tracking = trackingRepository.findByOrderIdAndTenantId(orderId, tenantId).orElse(null);
        List<DeliveryLocationHistory> history = includeHistory
                ? historyRepository.findAllByOrderIdAndTenantIdOrderByRecordedAtAsc(orderId, tenantId)
                : Collections.emptyList();

        return trackingMapper.toResponse(order, tracking, history, true, false);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DeliveryTrackingResponse> getActiveTrackingsByTenant(UUID tenantId) {
        return trackingRepository.findAllByTenantIdAndIsActiveTrueOrderByUpdatedAtDesc(tenantId)
                .stream()
                .filter(t -> t.getOrder() != null && t.getOrder().getStatus() == OrderStatus.EN_CAMINO)
                .map(t -> trackingMapper.toResponse(t.getOrder(), t, Collections.emptyList(), true, false))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryTrackingResponse getOrderTrackingForCustomer(String slug, UUID orderId) {
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = customer.getUser() != null && customer.getUser().getId() != null
                ? customer.getUser().getId()
                : customer.getId().getUserId();

        Order order = orderRepository.findByIdAndTenantIdAndCustomerUserId(orderId, tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido no encontrado en tu historial"));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("El seguimiento de reparto solo está disponible para pedidos a domicilio (DELIVERY)");
        }

        DeliveryTracking tracking = trackingRepository.findByOrderIdAndTenantId(orderId, tenantId).orElse(null);

        // Privacidad: el cliente solo ve las coordenadas en vivo del repartidor mientras el pedido está EN_CAMINO
        boolean canSeeLiveDriverCoords = order.getStatus() == OrderStatus.EN_CAMINO
                && tracking != null
                && Boolean.TRUE.equals(tracking.getIsActive());

        return trackingMapper.toResponse(
                order,
                tracking,
                Collections.emptyList(),
                canSeeLiveDriverCoords,
                false
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryEstimateResponse estimateDeliveryBySlug(String slug, Double latitude, Double longitude) {
        return estimateDeliveryBySlug(slug, latitude, longitude, null);
    }

    @Override
    @Transactional(readOnly = true)
    public DeliveryEstimateResponse estimateDeliveryBySlug(
            String slug,
            Double latitude,
            Double longitude,
            BigDecimal subtotal
    ) {
        Point customerPoint = GeoUtils.createPoint(latitude, longitude);

        Tenant tenant = tenantRepository.findBySlug(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Restaurante no encontrado con slug: " + slug));

        if (Boolean.FALSE.equals(tenant.getIsActive())) {
            throw new BadRequestException("El restaurante '" + tenant.getName() + "' no se encuentra activo actualmente");
        }
        if (tenant.getLocation() == null) {
            throw new BadRequestException("El restaurante aún no tiene configurada su ubicación geográfica");
        }

        EtaEstimate estimate = etaProvider.estimateFromStoreToCustomer(tenant.getLocation(), customerPoint);
        BigDecimal maxRadius = tenant.getDeliveryRadiusKm();
        boolean deliveryEnabled = !Boolean.FALSE.equals(tenant.getDeliveryEnabled());
        boolean withinCoverage = deliveryEnabled
                && (maxRadius == null || estimate.straightDistanceKm().compareTo(maxRadius) <= 0);

        DeliveryPricingService pricing = deliveryPricingService != null
                ? deliveryPricingService
                : new DeliveryPricingService(deliveryFeeCalculator != null ? deliveryFeeCalculator : new DeliveryFeeCalculator());
        DeliveryPriceQuote quote = pricing.quote(
                tenant,
                DeliveryType.DELIVERY,
                estimate.estimatedRouteDistanceKm(),
                subtotal
        );

        String message;
        if (!deliveryEnabled) {
            message = "El servicio de delivery no está habilitado para este restaurante";
        } else if (withinCoverage) {
            message = estimate.message();
        } else {
            message = String.format(
                    "Tu ubicación está fuera de la zona de cobertura del restaurante (%.2f km > %.2f km máx.)",
                    estimate.straightDistanceKm(),
                    maxRadius
            );
        }

        return DeliveryEstimateResponse.builder()
                .tenantId(tenant.getId())
                .tenantSlug(tenant.getSlug())
                .tenantName(tenant.getName())
                .withinCoverage(withinCoverage)
                .maxDeliveryRadiusKm(maxRadius)
                .straightDistanceKm(estimate.straightDistanceKm())
                .estimatedRouteDistanceKm(estimate.estimatedRouteDistanceKm())
                .deliveryFee(quote.deliveryFee())
                .originalDeliveryFee(quote.originalDeliveryFee())
                .freeDeliveryApplied(quote.freeDeliveryApplied())
                .cappedByMaxFee(quote.cappedByMaxFee())
                .freeDeliveryMinSubtotal(quote.freeDeliveryMinSubtotal())
                .maxDeliveryFee(quote.maxDeliveryFee())
                .amountForFreeDelivery(quote.amountForFreeDelivery())
                .estimatedDeliveryMinutes(withinCoverage ? estimate.estimatedMinutes() : null)
                .minMinutes(withinCoverage ? estimate.minMinutes() : null)
                .maxMinutes(withinCoverage ? estimate.maxMinutes() : null)
                .estimatedArrivalAt(withinCoverage ? estimate.estimatedArrivalAt() : null)
                .message(message)
                .build();
    }

    @Override
    @Transactional
    public void onOrderDispatched(Order order) {
        if (order == null || order.getTenant() == null) {
            return;
        }
        if (order.getDeliveryType() != DeliveryType.DELIVERY || order.getDeliveryStaff() == null) {
            broadcastOrderState(order);
            return;
        }
        Tenant tenant = order.getTenant();
        Point initialLocation = tenant.getLocation() != null
                ? tenant.getLocation()
                : order.getDeliveryLocation();

        if (initialLocation == null) {
            broadcastOrderState(order);
            return;
        }

        OffsetDateTime now = OffsetDateTime.now();
        DeliveryTracking tracking = trackingRepository
                .findByOrderIdAndTenantId(order.getId(), tenant.getId())
                .orElseGet(() -> DeliveryTracking.builder()
                        .order(order)
                        .tenant(tenant)
                        .location(initialLocation)
                        .recordedAt(now)
                        .build());

        tracking.setDriver(order.getDeliveryStaff());
        if (tracking.getLocation() == null) {
            tracking.setLocation(initialLocation);
        }
        tracking.setRemainingDistanceKm(order.getEstimatedDistanceKm());
        tracking.setEtaMinutes(order.getEstimatedDeliveryMinutes());
        tracking.setIsActive(true);
        tracking.setUpdatedAt(now);
        if (tracking.getRecordedAt() == null) {
            tracking.setRecordedAt(now);
        }
        DeliveryTracking savedTracking = trackingRepository.save(tracking);
        DeliveryTrackingResponse response = trackingMapper.toResponse(
                order, savedTracking, Collections.emptyList(), true, false
        );
        broadcastIfAvailable(tenant.getId(), order.getId(), response);
        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenant.getId(), RealtimeTopic.TRACKING, "TRACKING_STARTED", order.getId(), null);
        }
    }

    @Override
    @Transactional
    public void onOrderClosed(Order order) {
        if (order == null || order.getId() == null || order.getTenant() == null) {
            return;
        }
        pendingJumpCandidates.remove(order.getId());
        UUID tenantId = order.getTenant().getId();
        DeliveryTracking savedTracking = trackingRepository.findByOrderIdAndTenantId(order.getId(), tenantId)
                .map(tracking -> {
                    tracking.setIsActive(false);
                    tracking.setRemainingDistanceKm(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP));
                    tracking.setEtaMinutes(0);
                    tracking.setUpdatedAt(OffsetDateTime.now());
                    return trackingRepository.save(tracking);
                })
                .orElse(null);

        DeliveryTrackingResponse response = trackingMapper.toResponse(
                order, savedTracking, Collections.emptyList(), false, false
        );
        broadcastIfAvailable(tenantId, order.getId(), response);
        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.TRACKING, "TRACKING_CLOSED", order.getId(), null);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public void broadcastOrderState(Order order) {
        if (order == null || order.getId() == null || order.getTenant() == null || order.getTenant().getId() == null) {
            return;
        }
        if (trackingSseService == null) {
            return;
        }
        UUID tenantId = order.getTenant().getId();
        DeliveryTracking tracking = trackingRepository.findByOrderIdAndTenantId(order.getId(), tenantId).orElse(null);
        boolean includeLiveCoords = order.getStatus() == OrderStatus.EN_CAMINO;
        DeliveryTrackingResponse response = trackingMapper.toResponse(
                order, tracking, Collections.emptyList(), includeLiveCoords, false
        );
        broadcastIfAvailable(tenantId, order.getId(), response);
    }

    @Override
    public TrackingStreamTicketResponse issueTenantStreamTicket(UUID tenantId) {
        if (trackingStreamTicketService == null) {
            throw new IllegalStateException("El servicio de tickets SSE de tracking no está disponible");
        }
        UUID userId = currentUserProvider.getCurrentUserId();
        return trackingStreamTicketService.issueTenantTicket(tenantId, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public SseEmitter subscribeToTenantStream(UUID tenantId, String ticket) {
        if (trackingSseService == null) {
            throw new IllegalStateException("El servicio SSE de tracking no está disponible");
        }

        if (ticket != null && !ticket.isBlank()) {
            if (trackingStreamTicketService == null) {
                throw new UnauthorizedException("Ticket SSE inválido, expirado o ya utilizado");
            }
            trackingStreamTicketService.consumeTenantTicket(ticket, tenantId)
                    .orElseThrow(() -> new UnauthorizedException("Ticket SSE inválido, expirado o ya utilizado"));
        } else if (currentUserProvider != null && currentUserProvider.getCurrentEmailOptional().isPresent()) {
            boolean allowed = tenantAccessService != null && tenantAccessService.hasAnyRole(
                    tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN
            );
            if (!allowed) {
                throw new ForbiddenException("No tiene permisos para suscribirse al tracking del restaurante");
            }
        } else {
            throw new UnauthorizedException("No autorizado: token inválido, expirado o ausente");
        }

        return trackingSseService.subscribeTenant(tenantId);
    }

    @Override
    @Transactional(readOnly = true)
    public TrackingStreamTicketResponse issueOrderStreamTicket(String slug, UUID orderId) {
        if (trackingStreamTicketService == null) {
            throw new IllegalStateException("El servicio de tickets SSE de tracking no está disponible");
        }
        TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
        UUID tenantId = customer.getTenant().getId();
        UUID userId = resolveCustomerUserId(customer);

        Order order = orderRepository.findByIdAndTenantIdAndCustomerUserId(orderId, tenantId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido no encontrado en tu historial"));

        if (order.getDeliveryType() != DeliveryType.DELIVERY) {
            throw new BadRequestException("El seguimiento de reparto solo está disponible para pedidos a domicilio (DELIVERY)");
        }

        return trackingStreamTicketService.issueOrderTicket(tenantId, orderId, userId);
    }

    @Override
    @Transactional(readOnly = true)
    public SseEmitter subscribeToOrderStream(String slug, UUID orderId, String ticket) {
        if (trackingSseService == null) {
            throw new IllegalStateException("El servicio SSE de tracking no está disponible");
        }

        Tenant tenant = tenantRepository.findBySlug(slug)
                .orElseThrow(() -> new ResourceNotFoundException("Restaurante no encontrado con slug: " + slug));
        UUID tenantId = tenant.getId();

        if (ticket != null && !ticket.isBlank()) {
            if (trackingStreamTicketService == null) {
                throw new UnauthorizedException("Ticket SSE inválido, expirado o ya utilizado");
            }
            trackingStreamTicketService.consumeOrderTicket(ticket, tenantId, orderId)
                    .orElseThrow(() -> new UnauthorizedException("Ticket SSE inválido, expirado o ya utilizado"));
        } else if (currentUserProvider != null && currentUserProvider.getCurrentEmailOptional().isPresent()) {
            TenantCustomer customer = currentCustomerResolver.resolveBySlug(slug);
            UUID userId = resolveCustomerUserId(customer);
            Order order = orderRepository.findByIdAndTenantIdAndCustomerUserId(orderId, tenantId, userId)
                    .orElseThrow(() -> new ResourceNotFoundException("Pedido no encontrado en tu historial"));
            if (order.getDeliveryType() != DeliveryType.DELIVERY) {
                throw new BadRequestException("El seguimiento de reparto solo está disponible para pedidos a domicilio (DELIVERY)");
            }
        } else {
            throw new UnauthorizedException("No autorizado: token inválido, expirado o ausente");
        }

        return trackingSseService.subscribeOrder(orderId, tenantId);
    }

    public void setWebhookSecret(String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    private UUID resolveCustomerUserId(TenantCustomer customer) {
        return customer.getUser() != null && customer.getUser().getId() != null
                ? customer.getUser().getId()
                : customer.getId().getUserId();
    }

    private boolean isValidWebhookSecret(String providedSecret) {
        if (providedSecret == null || providedSecret.isBlank() || webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        return MessageDigest.isEqual(
                providedSecret.trim().getBytes(StandardCharsets.UTF_8),
                webhookSecret.trim().getBytes(StandardCharsets.UTF_8)
        );
    }

    private boolean isCoarseReading(Double accuracyM) {
        return accuracyM != null && accuracyM > properties.getMaxAcceptableAccuracyM();
    }

    private boolean isDegradedAccuracyRegression(DeliveryTracking existing, Double newAccuracyM, long elapsedSeconds) {
        if (existing.getAccuracyM() == null || newAccuracyM == null) {
            return false;
        }
        return existing.getAccuracyM() <= properties.getPreciseAccuracyThresholdM()
                && elapsedSeconds >= 0
                && elapsedSeconds <= properties.getDegradedAccuracyWindowSeconds()
                && newAccuracyM > properties.getDegradedAccuracyThresholdM();
    }

    private boolean isSyntheticInitialSeed(Order order, DeliveryTracking existing) {
        if (existing.getAccuracyM() != null || existing.getHeading() != null || existing.getSpeedKmh() != null) {
            return false;
        }
        Point existingLocation = existing.getLocation();
        if (existingLocation == null || order == null) {
            return false;
        }
        Point initialSeedLocation = order.getTenant() != null && order.getTenant().getLocation() != null
                ? order.getTenant().getLocation()
                : order.getDeliveryLocation();
        return initialSeedLocation != null
                && GeoUtils.calculateDistanceKm(existingLocation, initialSeedLocation) < SYNTHETIC_SEED_MATCH_KM;
    }

    private boolean isConfirmedJumpRecovery(UUID orderId, Point currentPoint, OffsetDateTime now) {
        PendingJumpCandidate previous = pendingJumpCandidates.get(orderId);
        if (previous == null || previous.location() == null || previous.recordedAt() == null) {
            return false;
        }
        long ageSeconds = Duration.between(previous.recordedAt(), now).getSeconds();
        if (ageSeconds < 0 || ageSeconds > properties.getJumpRecoveryWindowSeconds()) {
            return false;
        }
        double candidateDistanceM = GeoUtils.calculateDistanceKm(previous.location(), currentPoint) * 1000.0;
        return candidateDistanceM <= properties.getJumpRecoveryRadiusM();
    }

    private void recordJumpCandidate(UUID orderId, Point currentPoint, OffsetDateTime now) {
        if (pendingJumpCandidates.size() >= MAX_PENDING_JUMP_CANDIDATES) {
            OffsetDateTime cutoff = now.minusSeconds(properties.getJumpRecoveryWindowSeconds());
            pendingJumpCandidates.entrySet().removeIf(entry ->
                    entry.getValue() == null
                            || entry.getValue().recordedAt() == null
                            || entry.getValue().recordedAt().isBefore(cutoff));
        }
        pendingJumpCandidates.put(orderId, new PendingJumpCandidate(currentPoint, now));
    }

    private void broadcastIfAvailable(UUID tenantId, UUID orderId, DeliveryTrackingResponse response) {
        if (trackingSseService != null && response != null) {
            trackingSseService.broadcast(tenantId, orderId, response);
        }
    }

    private void validateDriverPermission(UUID tenantId, Order order) {
        TenantStaffRole role = tenantAccessService != null
                ? tenantAccessService.getCurrentUserRoleInTenant(tenantId).orElse(null)
                : null;

        if (role == TenantStaffRole.OWNER || role == TenantStaffRole.ADMIN) {
            return;
        }

        UUID actorUserId = null;
        if (currentUserProvider != null) {
            try {
                actorUserId = currentUserProvider.getCurrentUserId();
            } catch (Exception ignored) {
            }
        }

        if (order.getDeliveryStaff() == null
                || actorUserId == null
                || !actorUserId.equals(order.getDeliveryStaff().getId())) {
            throw new ForbiddenException("Solo el repartidor asignado a este pedido puede acceder o actualizar su ubicación");
        }
    }
}

