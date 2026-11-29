package lat.nexofood.api.modules.inventory.application.service;

import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.inventory.domain.ProductStock;
import lat.nexofood.api.modules.inventory.domain.ProductStockEntry;
import lat.nexofood.api.modules.inventory.infrastructure.repository.ProductStockEntryRepository;
import lat.nexofood.api.modules.inventory.infrastructure.repository.ProductStockRepository;
import lat.nexofood.api.modules.inventory.web.dto.request.ProductStockEntryRequest;
import lat.nexofood.api.modules.inventory.web.dto.response.InventoryItemStatusResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.ProductStockEntryResponse;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class InventoryServiceImpl implements InventoryService {

    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);

    private final ProductRepository productRepository;
    private final TenantRepository tenantRepository;
    private final ProductStockRepository productStockRepository;
    private final ProductStockEntryRepository productStockEntryRepository;
    private final CurrentUserProvider currentUserProvider;
    private final NotificationService notificationService;

    @Autowired
    public InventoryServiceImpl(
            ProductRepository productRepository,
            TenantRepository tenantRepository,
            ProductStockRepository productStockRepository,
            ProductStockEntryRepository productStockEntryRepository,
            @Autowired(required = false) CurrentUserProvider currentUserProvider,
            @Autowired(required = false) NotificationService notificationService
    ) {
        this.productRepository = productRepository;
        this.tenantRepository = tenantRepository;
        this.productStockRepository = productStockRepository;
        this.productStockEntryRepository = productStockEntryRepository;
        this.currentUserProvider = currentUserProvider;
        this.notificationService = notificationService;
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
                    .build();
        });

        return PageResponse.from(mapped);
    }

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
