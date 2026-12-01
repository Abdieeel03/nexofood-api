package lat.nexofood.api.modules.inventory.application.service;

import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.identity.domain.User;
import lat.nexofood.api.modules.identity.infrastructure.repository.UserRepository;
import lat.nexofood.api.modules.inventory.domain.ProductStock;
import lat.nexofood.api.modules.inventory.domain.ProductStockEntry;
import lat.nexofood.api.modules.inventory.infrastructure.repository.ProductStockEntryRepository;
import lat.nexofood.api.modules.inventory.infrastructure.repository.ProductStockRepository;
import lat.nexofood.api.modules.inventory.web.dto.request.ProductStockEntryRequest;
import lat.nexofood.api.modules.inventory.web.dto.response.BulkReleaseReservationsResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.InventoryItemStatusResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.ProductStockEntryResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.StockReservationItemResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.StockReservationResponse;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.payment.application.service.MercadoPagoOAuthService;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
import lat.nexofood.api.modules.realtime.application.service.TenantRealtimeEventPublisher;
import lat.nexofood.api.modules.realtime.domain.RealtimeTopic;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Service
public class InventoryServiceImpl implements InventoryService {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
    private static final String RELEASED_BY_MERCHANT_DETAIL = "released_by_merchant";

    private final ProductRepository productRepository;
    private final TenantRepository tenantRepository;
    private final ProductStockRepository productStockRepository;
    private final ProductStockEntryRepository productStockEntryRepository;
    private final CurrentUserProvider currentUserProvider;
    private final NotificationService notificationService;
    private final PaymentRepository paymentRepository;
    private final ProductStockService productStockService;
    private final UserRepository userRepository;
    private final MercadoPagoClient mercadoPagoClient;
    private final MercadoPagoOAuthService mercadoPagoOAuthService;

    @Autowired(required = false)
    private TenantRealtimeEventPublisher realtimeEventPublisher;

    @Autowired
    public InventoryServiceImpl(
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            ProductStockRepository productStockRepository,
            ProductStockEntryRepository productStockEntryRepository,
            @Autowired(required = false) CurrentUserProvider currentUserProvider,
            @Autowired(required = false) NotificationService notificationService,
            @Autowired(required = false) PaymentRepository paymentRepository,
            @Autowired(required = false) ProductStockService productStockService,
            @Autowired(required = false) UserRepository userRepository,
            @Autowired(required = false) MercadoPagoClient mercadoPagoClient,
            @Autowired(required = false) MercadoPagoOAuthService mercadoPagoOAuthService
    ) {
        this.productRepository = productRepository;
        this.tenantRepository = tenantRepository;
        this.productStockRepository = productStockRepository;
        this.productStockEntryRepository = productStockEntryRepository;
        this.currentUserProvider = currentUserProvider;
        this.notificationService = notificationService;
        this.paymentRepository = paymentRepository;
        this.productStockService = productStockService;
        this.userRepository = userRepository;
        this.mercadoPagoClient = mercadoPagoClient;
        this.mercadoPagoOAuthService = mercadoPagoOAuthService;
    }

    public InventoryServiceImpl(
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            ProductStockRepository productStockRepository,
            ProductStockEntryRepository productStockEntryRepository,
            CurrentUserProvider currentUserProvider,
            NotificationService notificationService
    ) {
        this(
                productRepository,
                tenantRepository,
                productStockRepository,
                productStockEntryRepository,
                currentUserProvider,
                notificationService,
                null,
                null,
                null,
                null,
                null
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<InventoryItemStatusResponse> getInventoryStatus(
            UUID tenantId,
            UUID categoryId,
            String search,
            Boolean availableOnly,
            Pageable pageable
    ) {
        Specification<Product> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenant").get("id"), tenantId));
            if (categoryId != null) {
                predicates.add(cb.equal(root.get("category").get("id"), categoryId));
            }
            if (Boolean.TRUE.equals(availableOnly)) {
                predicates.add(cb.isTrue(root.get("isAvailable")));
            }
            if (search != null && !search.isBlank()) {
                predicates.add(cb.like(
                        cb.lower(root.get("name")),
                        "%" + search.trim().toLowerCase() + "%"
                ));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable effectivePageable = resolveProductPageable(pageable);
        Page<Product> productPage = productRepository.findAll(spec, effectivePageable);

        List<UUID> productIds = productPage.getContent().stream()
                .map(Product::getId)
                .filter(id -> id != null)
                .toList();

        Map<UUID, ProductStock> stockByProductId = new HashMap<>();
        Map<UUID, ProductStockEntryRepository.ProductEntrySummaryProjection> summaryByProductId = new HashMap<>();
        Map<UUID, Integer> reservedByProductId = new HashMap<>();

        if (!productIds.isEmpty()) {
            List<ProductStock> stocks = productStockRepository.findAllByTenantIdAndProductIdIn(tenantId, productIds);
            if (stocks != null) {
                for (ProductStock ps : stocks) {
                    if (ps.getProduct() != null && ps.getProduct().getId() != null) {
                        stockByProductId.put(ps.getProduct().getId(), ps);
                    }
                }
            }
            List<ProductStockEntryRepository.ProductEntrySummaryProjection> summaries =
                    productStockEntryRepository.summarizeByTenantAndProductIds(tenantId, productIds);
            if (summaries != null) {
                for (ProductStockEntryRepository.ProductEntrySummaryProjection s : summaries) {
                    if (s.getProductId() != null) {
                        summaryByProductId.put(s.getProductId(), s);
                    }
                }
            }
            reservedByProductId.putAll(computeReservedQuantitiesByProduct(tenantId));
        }

        Page<InventoryItemStatusResponse> mapped = productPage.map(product -> {
            ProductStock ps = stockByProductId.get(product.getId());
            ProductStockEntryRepository.ProductEntrySummaryProjection summary = summaryByProductId.get(product.getId());

            Integer currentStock = ps != null && ps.getCurrentStock() != null
                    ? ps.getCurrentStock()
                    : (product.getStock() != null ? product.getStock() : 0);
            BigDecimal lastUnitCost = product.getCost() != null
                    ? product.getCost().setScale(2, RoundingMode.HALF_UP)
                    : ZERO;
            Long totalEntriesCount = summary != null && summary.getEntriesCount() != null
                    ? summary.getEntriesCount()
                    : 0L;
            BigDecimal totalAccumulatedCost = summary != null && summary.getAccumulatedCost() != null
                    ? summary.getAccumulatedCost().setScale(2, RoundingMode.HALF_UP)
                    : ZERO;
            OffsetDateTime updatedAt = ps != null && ps.getUpdatedAt() != null
                    ? ps.getUpdatedAt()
                    : product.getUpdatedAt();
            Integer reservedQuantity = reservedByProductId.getOrDefault(product.getId(), 0);

            return InventoryItemStatusResponse.builder()
                    .productId(product.getId())
                    .productName(product.getName())
                    .categoryId(product.getCategory() != null ? product.getCategory().getId() : null)
                    .categoryName(product.getCategory() != null ? product.getCategory().getName() : null)
                    .imageUrl(product.getImageUrl())
                    .isAvailable(product.getIsAvailable())
                    .currentStock(currentStock)
                    .lastUnitCost(lastUnitCost)
                    .totalEntriesCount(totalEntriesCount)
                    .totalAccumulatedCost(totalAccumulatedCost)
                    .updatedAt(updatedAt)
                    .reservedQuantity(reservedQuantity)
                    .build();
        });

        return PageResponse.from(mapped);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StockReservationResponse> getStockReservations(UUID tenantId) {
        if (paymentRepository == null || tenantId == null) {
            return List.of();
        }
        List<Payment> activeReservations = paymentRepository.findActiveStockReservations(tenantId);
        if (activeReservations == null || activeReservations.isEmpty()) {
            return List.of();
        }
        List<Payment> filtered = activeReservations.stream()
                .filter(this::isReleasableReservation)
                .toList();
        return toStockReservationResponses(tenantId, filtered);
    }

    @Override
    @CacheEvict(value = "storefront_menu", allEntries = true)
    @Transactional
    public StockReservationResponse releaseStockReservation(UUID tenantId, UUID paymentId) {
        if (paymentRepository == null) {
            throw new ResourceNotFoundException("Reserva de pago no encontrada con ID: " + paymentId);
        }
        Payment locked = paymentRepository.findByIdForUpdate(paymentId)
                .orElseThrow(() -> new ResourceNotFoundException("Reserva de pago no encontrada con ID: " + paymentId));

        if (locked.getTenant() == null || !tenantId.equals(locked.getTenant().getId())) {
            throw new ResourceNotFoundException("Reserva de pago no encontrada para este restaurante: " + paymentId);
        }

        ReleaseOutcome outcome = releaseLockedReservation(locked, tenantId);
        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.INVENTORY, "RESERVATION_RELEASED", paymentId, null);
        }
        return toStockReservationResponses(tenantId, List.of(outcome.payment())).getFirst();
    }

    @Override
    @CacheEvict(value = "storefront_menu", allEntries = true)
    @Transactional
    public BulkReleaseReservationsResponse releaseStockReservations(UUID tenantId, boolean onlyExpired) {
        if (paymentRepository == null || tenantId == null) {
            return BulkReleaseReservationsResponse.builder()
                    .releasedCount(0)
                    .restoredUnits(0)
                    .build();
        }

        List<Payment> activeReservations = paymentRepository.findActiveStockReservations(tenantId);
        if (activeReservations == null || activeReservations.isEmpty()) {
            return BulkReleaseReservationsResponse.builder()
                    .releasedCount(0)
                    .restoredUnits(0)
                    .build();
        }

        OffsetDateTime now = OffsetDateTime.now();
        int releasedCount = 0;
        int restoredUnits = 0;

        for (Payment candidate : activeReservations) {
            if (candidate == null || candidate.getId() == null || !isReleasableReservation(candidate)) {
                continue;
            }
            if (onlyExpired && !isExpired(candidate, now)) {
                continue;
            }

            Payment locked = paymentRepository.findByIdForUpdate(candidate.getId()).orElse(null);
            if (locked == null
                    || locked.getTenant() == null
                    || !tenantId.equals(locked.getTenant().getId())
                    || !isReleasableReservation(locked)) {
                continue;
            }
            if (onlyExpired && !isExpired(locked, now)) {
                continue;
            }

            ReleaseOutcome outcome = releaseLockedReservation(locked, tenantId);
            releasedCount++;
            restoredUnits += outcome.restoredUnits();
        }

        if (releasedCount > 0 && realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.INVENTORY, "RESERVATIONS_RELEASED");
        }

        return BulkReleaseReservationsResponse.builder()
                .releasedCount(releasedCount)
                .restoredUnits(restoredUnits)
                .build();
    }

    private ReleaseOutcome releaseLockedReservation(Payment payment, UUID tenantId) {
        if (!isReleasableReservation(payment)) {
            throw new BadRequestException("Esta reserva ya fue procesada o liberada.");
        }

        cancelMercadoPagoOrderBestEffort(payment);

        Map<UUID, Integer> quantities = extractQuantitiesFromDraft(payment.getCheckoutSnapshot());
        if (productStockService != null && !quantities.isEmpty()) {
            productStockService.restoreStock(tenantId, quantities);
        }

        payment.setStockReserved(false);
        payment.setStatus(PaymentStatus.CANCELED);
        payment.setStatusDetail(RELEASED_BY_MERCHANT_DETAIL);
        Payment saved = paymentRepository.save(payment);
        Payment effectivePayment = saved != null ? saved : payment;

        int restoredUnits = quantities.values().stream().mapToInt(Integer::intValue).sum();
        return new ReleaseOutcome(effectivePayment, restoredUnits);
    }

    private void cancelMercadoPagoOrderBestEffort(Payment payment) {
        if (payment == null
                || payment.getMpOrderId() == null
                || payment.getMpOrderId().isBlank()
                || mercadoPagoClient == null
                || mercadoPagoOAuthService == null) {
            return;
        }
        Tenant tenant = payment.getTenant();
        if (tenant == null || !tenant.isMercadoPagoConnected()) {
            return;
        }
        try {
            String accessToken = mercadoPagoOAuthService.getValidAccessToken(tenant);
            if (accessToken != null && !accessToken.isBlank()) {
                mercadoPagoClient.cancelOrder(accessToken, "release-" + payment.getId(), payment.getMpOrderId());
            }
        } catch (Exception ex) {
            log.warn("No se pudo cancelar la orden {} en Mercado Pago al liberar la reserva {}: {}",
                    payment.getMpOrderId(), payment.getId(), ex.getMessage());
        }
    }

    private boolean isReleasableReservation(Payment payment) {
        return payment != null
                && payment.getStatus() == PaymentStatus.PENDING
                && Boolean.TRUE.equals(payment.getStockReserved())
                && payment.getOrder() == null;
    }

    private boolean isExpired(Payment payment, OffsetDateTime now) {
        return payment != null
                && payment.getExpiresAt() != null
                && payment.getExpiresAt().isBefore(now);
    }

    private Map<UUID, Integer> computeReservedQuantitiesByProduct(UUID tenantId) {
        Map<UUID, Integer> reservedByProductId = new HashMap<>();
        if (paymentRepository == null || tenantId == null) {
            return reservedByProductId;
        }
        List<Payment> activeReservations = paymentRepository.findActiveStockReservations(tenantId);
        if (activeReservations == null) {
            return reservedByProductId;
        }
        for (Payment reservation : activeReservations) {
            if (!isReleasableReservation(reservation)) {
                continue;
            }
            Map<UUID, Integer> quantities = extractQuantitiesFromDraft(reservation.getCheckoutSnapshot());
            quantities.forEach((productId, qty) -> reservedByProductId.merge(productId, qty, Integer::sum));
        }
        return reservedByProductId;
    }

    private Map<UUID, Integer> extractQuantitiesFromDraft(OrderDraft draft) {
        Map<UUID, Integer> quantities = new LinkedHashMap<>();
        if (draft == null || draft.items() == null) {
            return quantities;
        }
        for (OrderDraftItem item : draft.items()) {
            if (item != null && item.productId() != null && item.quantity() != null && item.quantity() > 0) {
                quantities.merge(item.productId(), item.quantity(), Integer::sum);
            }
        }
        return quantities;
    }

    private List<StockReservationResponse> toStockReservationResponses(UUID tenantId, List<Payment> payments) {
        if (payments == null || payments.isEmpty()) {
            return List.of();
        }

        Set<UUID> customerIds = new LinkedHashSet<>();
        Set<UUID> missingProductIds = new LinkedHashSet<>();

        for (Payment payment : payments) {
            UUID customerId = resolveCustomerId(payment);
            if (customerId != null) {
                customerIds.add(customerId);
            }
            OrderDraft draft = payment.getCheckoutSnapshot();
            if (draft != null && draft.items() != null) {
                for (OrderDraftItem item : draft.items()) {
                    if (item != null
                            && item.productId() != null
                            && (item.productName() == null || item.productName().isBlank())) {
                        missingProductIds.add(item.productId());
                    }
                }
            }
        }

        Map<UUID, User> usersById = new HashMap<>();
        if (userRepository != null && !customerIds.isEmpty()) {
            List<User> users = userRepository.findAllById(customerIds);
            if (users != null) {
                for (User user : users) {
                    if (user != null && user.getId() != null) {
                        usersById.put(user.getId(), user);
                    }
                }
            }
        }

        Map<UUID, String> productNamesById = new HashMap<>();
        if (productRepository != null && !missingProductIds.isEmpty()) {
            List<Product> products = productRepository.findAllById(missingProductIds);
            if (products != null) {
                for (Product product : products) {
                    if (product != null
                            && product.getId() != null
                            && (product.getTenant() == null || tenantId.equals(product.getTenant().getId()))) {
                        productNamesById.put(product.getId(), product.getName());
                    }
                }
            }
        }

        OffsetDateTime now = OffsetDateTime.now();
        List<StockReservationResponse> responses = new ArrayList<>(payments.size());

        for (Payment payment : payments) {
            UUID customerId = resolveCustomerId(payment);
            User customer = customerId != null ? usersById.get(customerId) : null;
            OrderDraft draft = payment.getCheckoutSnapshot();

            List<StockReservationItemResponse> items = new ArrayList<>();
            if (draft != null && draft.items() != null) {
                for (OrderDraftItem item : draft.items()) {
                    if (item == null) {
                        continue;
                    }
                    String productName = (item.productName() != null && !item.productName().isBlank())
                            ? item.productName()
                            : (item.productId() != null ? productNamesById.get(item.productId()) : null);
                    items.add(StockReservationItemResponse.builder()
                            .productId(item.productId())
                            .productName(productName)
                            .quantity(item.quantity())
                            .unitPrice(item.unitPrice())
                            .build());
                }
            }

            OffsetDateTime expiresAt = payment.getExpiresAt();
            BigDecimal totalAmount = payment.getAmount() != null
                    ? payment.getAmount()
                    : (draft != null ? draft.total() : null);

            responses.add(StockReservationResponse.builder()
                    .paymentId(payment.getId())
                    .mpOrderId(payment.getMpOrderId())
                    .customerName(customer != null ? customer.getFullName() : null)
                    .customerEmail(customer != null ? customer.getEmail() : null)
                    .customerPhone(customer != null ? customer.getPhone() : null)
                    .totalAmount(totalAmount)
                    .currency(payment.getCurrency())
                    .createdAt(payment.getCreatedAt())
                    .expiresAt(expiresAt)
                    .expired(isExpired(payment, now))
                    .items(items)
                    .build());
        }

        return responses;
    }

    private UUID resolveCustomerId(Payment payment) {
        if (payment == null) {
            return null;
        }
        if (payment.getCustomerId() != null) {
            return payment.getCustomerId();
        }
        return payment.getCheckoutSnapshot() != null ? payment.getCheckoutSnapshot().customerUserId() : null;
    }

    private record ReleaseOutcome(Payment payment, int restoredUnits) {}

    @Override
    @CacheEvict(value = "storefront_menu", allEntries = true)
    @Transactional
    public ProductStockEntryResponse registerStockEntry(UUID tenantId, ProductStockEntryRequest request) {
        if (request == null || request.productId() == null) {
            throw new BadRequestException("El producto es obligatorio para registrar un ingreso de stock.");
        }
        if (request.quantity() == null || request.quantity() <= 0) {
            throw new BadRequestException("La cantidad a ingresar debe ser mayor a cero.");
        }
        if (request.unitCost() == null || request.unitCost().compareTo(BigDecimal.ZERO) < 0) {
            throw new BadRequestException("El costo unitario no puede ser negativo.");
        }

        Product product = productRepository.findByIdAndTenantIdForUpdate(request.productId(), tenantId)
                .or(() -> productRepository.findByIdAndTenantId(request.productId(), tenantId))
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Producto no encontrado con ID: " + request.productId()
                ));

        Tenant tenant = product.getTenant() != null
                ? product.getTenant()
                : tenantRepository.findById(tenantId)
                        .orElseThrow(() -> new ResourceNotFoundException("Tenant no encontrado con ID: " + tenantId));

        ProductStock productStock = productStockRepository.findByProductIdAndTenantIdForUpdate(product.getId(), tenantId)
                .or(() -> productStockRepository.findByProductIdAndTenantId(product.getId(), tenantId))
                .orElseGet(() -> ProductStock.builder()
                        .tenant(tenant)
                        .product(product)
                        .currentStock(product.getStock() != null ? product.getStock() : 0)
                        .build());

        int baseStock = productStock.getCurrentStock() != null
                ? productStock.getCurrentStock()
                : (product.getStock() != null ? product.getStock() : 0);
        int updatedStock = baseStock + request.quantity();

        BigDecimal scaledUnitCost = request.unitCost().setScale(2, RoundingMode.HALF_UP);
        BigDecimal totalCost = scaledUnitCost
                .multiply(BigDecimal.valueOf(request.quantity()))
                .setScale(2, RoundingMode.HALF_UP);

        productStock.updateStock(updatedStock);
        product.updateStock(updatedStock);
        product.setCost(scaledUnitCost);

        Product savedProduct = productRepository.save(product);
        Product effectiveProduct = savedProduct != null ? savedProduct : product;

        ProductStock savedStock = productStockRepository.save(productStock);
        ProductStock effectiveStock = savedStock != null ? savedStock : productStock;

        UUID actorUserId = resolveCurrentUserIdSafely();
        String normalizedNotes = request.notes() != null && !request.notes().isBlank()
                ? request.notes().trim()
                : null;

        ProductStockEntry entry = ProductStockEntry.builder()
                .tenant(tenant)
                .product(effectiveProduct)
                .productStock(effectiveStock)
                .quantity(request.quantity())
                .unitCost(scaledUnitCost)
                .totalCost(totalCost)
                .notes(normalizedNotes)
                .createdBy(actorUserId)
                .createdAt(OffsetDateTime.now())
                .build();

        ProductStockEntry savedEntry = productStockEntryRepository.save(entry);
        ProductStockEntry effectiveEntry = savedEntry != null ? savedEntry : entry;

        if (notificationService != null) {
            notificationService.checkAndNotifyProductStock(effectiveProduct);
        }

        if (realtimeEventPublisher != null) {
            realtimeEventPublisher.publish(tenantId, RealtimeTopic.INVENTORY, "STOCK_ENTRY_CREATED", effectiveProduct.getId(), null);
        }

        return toEntryResponse(effectiveEntry, effectiveStock.getCurrentStock());
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ProductStockEntryResponse> getStockEntries(
            UUID tenantId,
            UUID productId,
            LocalDate fromDate,
            LocalDate toDate,
            Pageable pageable
    ) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new BadRequestException("La fecha de inicio (fromDate) no puede ser posterior a la fecha fin (toDate).");
        }

        ZoneId zone = ZoneId.systemDefault();
        OffsetDateTime fromDateTime = fromDate != null ? fromDate.atStartOfDay(zone).toOffsetDateTime() : null;
        OffsetDateTime toDateTimeExclusive = toDate != null ? toDate.plusDays(1).atStartOfDay(zone).toOffsetDateTime() : null;

        Specification<ProductStockEntry> spec = (root, query, cb) -> {
            if (query != null && query.getResultType() != Long.class && query.getResultType() != long.class) {
                root.fetch("product", JoinType.LEFT);
                root.fetch("productStock", JoinType.LEFT);
            }
            List<Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenant").get("id"), tenantId));
            if (productId != null) {
                predicates.add(cb.equal(root.get("product").get("id"), productId));
            }
            if (fromDateTime != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("createdAt"), fromDateTime));
            }
            if (toDateTimeExclusive != null) {
                predicates.add(cb.lessThan(root.get("createdAt"), toDateTimeExclusive));
            }
            return cb.and(predicates.toArray(new Predicate[0]));
        };

        Pageable effectivePageable = resolveEntryPageable(pageable);
        Page<ProductStockEntry> page = productStockEntryRepository.findAll(spec, effectivePageable);
        Page<ProductStockEntryResponse> mapped = page.map(entry -> {
            Integer currentStock = entry.getProductStock() != null
                    ? entry.getProductStock().getCurrentStock()
                    : (entry.getProduct() != null ? entry.getProduct().getStock() : null);
            return toEntryResponse(entry, currentStock);
        });
        return PageResponse.from(mapped);
    }

    private Pageable resolveProductPageable(Pageable pageable) {
        if (pageable == null) {
            return PageRequest.of(0, 20, Sort.by(Sort.Direction.ASC, "name"));
        }
        if (pageable.isPaged() && pageable.getSort().isUnsorted()) {
            return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.ASC, "name"));
        }
        return pageable;
    }

    private Pageable resolveEntryPageable(Pageable pageable) {
        if (pageable == null) {
            return PageRequest.of(0, 20, Sort.by(Sort.Direction.DESC, "createdAt"));
        }
        if (pageable.isPaged() && pageable.getSort().isUnsorted()) {
            return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(Sort.Direction.DESC, "createdAt"));
        }
        return pageable;
    }

    private UUID resolveCurrentUserIdSafely() {
        if (currentUserProvider == null) {
            return null;
        }
        try {
            return currentUserProvider.getCurrentUserId();
        } catch (Exception ignored) {
            return null;
        }
    }

    private ProductStockEntryResponse toEntryResponse(ProductStockEntry entry, Integer currentStock) {
        if (entry == null) {
            return null;
        }
        return ProductStockEntryResponse.builder()
                .id(entry.getId())
                .tenantId(entry.getTenant() != null ? entry.getTenant().getId() : null)
                .productId(entry.getProduct() != null ? entry.getProduct().getId() : null)
                .productName(entry.getProduct() != null ? entry.getProduct().getName() : null)
                .productStockId(entry.getProductStock() != null ? entry.getProductStock().getId() : null)
                .quantity(entry.getQuantity())
                .unitCost(entry.getUnitCost() != null ? entry.getUnitCost().setScale(2, RoundingMode.HALF_UP) : ZERO)
                .totalCost(entry.getTotalCost() != null ? entry.getTotalCost().setScale(2, RoundingMode.HALF_UP) : ZERO)
                .currentStock(currentStock)
                .notes(entry.getNotes())
                .createdBy(entry.getCreatedBy())
                .createdAt(entry.getCreatedAt())
                .build();
    }
}
