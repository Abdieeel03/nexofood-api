package lat.nexofood.api.modules.inventory.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.domain.Category;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private ProductStockRepository productStockRepository;
    @Mock
    private ProductStockEntryRepository productStockEntryRepository;
    @Mock
    private CurrentUserProvider currentUserProvider;
    @Mock
    private NotificationService notificationService;

    private InventoryServiceImpl inventoryService;
    private UUID tenantId;
    private Tenant tenant;

    @BeforeEach
    void setUp() {
        inventoryService = new InventoryServiceImpl(
                productRepository,
                tenantRepository,
                productStockRepository,
                productStockEntryRepository,
                currentUserProvider,
                notificationService
        );
        tenantId = UUID.randomUUID();
        tenant = Tenant.builder().id(tenantId).name("Burger Bros").build();
    }

    @Test
    @DisplayName("registerStockEntry: incrementa ProductStock y Product.stock, actualiza Product.cost al último unitCost y guarda ProductStockEntry")
    void registerStockEntryUpdatesStockCostAndSavesEntry() {
        UUID productId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();

        Product product = Product.builder()
                .id(productId)
                .tenant(tenant)
                .name("Hamburguesa Clásica")
                .stock(0)
                .cost(new BigDecimal("0.00"))
                .isAvailable(true)
                .build();

        ProductStock stock = ProductStock.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .product(product)
                .currentStock(0)
                .build();

        when(productRepository.findByIdAndTenantIdForUpdate(productId, tenantId)).thenReturn(Optional.of(product));
        when(productStockRepository.findByProductIdAndTenantIdForUpdate(productId, tenantId)).thenReturn(Optional.of(stock));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));
        when(productStockRepository.save(any(ProductStock.class))).thenAnswer(inv -> inv.getArgument(0));
        when(currentUserProvider.getCurrentUserId()).thenReturn(userId);
        when(productStockEntryRepository.save(any(ProductStockEntry.class))).thenAnswer(inv -> {
            ProductStockEntry e = inv.getArgument(0);
            e.setId(UUID.randomUUID());
            return e;
        });

        // Primer ingreso: 10 unidades a S/ 8.50 = S/ 85.00
        ProductStockEntryResponse first = inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder()
                        .productId(productId)
                        .quantity(10)
                        .unitCost(new BigDecimal("8.50"))
                        .notes("Compra lote inicial")
                        .build()
        );

        assertThat(first.quantity()).isEqualTo(10);
        assertThat(first.unitCost()).isEqualByComparingTo("8.50");
        assertThat(first.totalCost()).isEqualByComparingTo("85.00");
        assertThat(first.currentStock()).isEqualTo(10);
        assertThat(first.createdBy()).isEqualTo(userId);
        assertThat(product.getStock()).isEqualTo(10);
        assertThat(product.getCost()).isEqualByComparingTo("8.50");
        assertThat(stock.getCurrentStock()).isEqualTo(10);

        // Segundo ingreso: 5 unidades a S/ 9.20 = S/ 46.00 -> stock 15, Product.cost actualizado a 9.20
        ProductStockEntryResponse second = inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder()
                        .productId(productId)
                        .quantity(5)
                        .unitCost(new BigDecimal("9.20"))
                        .notes("Reposición")
                        .build()
        );

        assertThat(second.totalCost()).isEqualByComparingTo("46.00");
        assertThat(second.currentStock()).isEqualTo(15);
        assertThat(product.getStock()).isEqualTo(15);
        assertThat(stock.getCurrentStock()).isEqualTo(15);
        assertThat(product.getCost()).isEqualByComparingTo("9.20");
        verify(notificationService, org.mockito.Mockito.times(2)).checkAndNotifyProductStock(product);
    }

    @Test
    @DisplayName("registerStockEntry: crea ProductStock bajo demanda para productos legados y valida límites")
    void registerStockEntryHandlesLegacyProductAndValidatesInputs() {
        UUID productId = UUID.randomUUID();
        Product legacyProduct = Product.builder()
                .id(productId)
                .tenant(tenant)
                .name("Gaseosa 500ml")
                .stock(4)
                .cost(new BigDecimal("2.00"))
                .isAvailable(true)
                .build();

        when(productRepository.findByIdAndTenantIdForUpdate(productId, tenantId)).thenReturn(Optional.of(legacyProduct));
        when(productStockRepository.findByProductIdAndTenantIdForUpdate(productId, tenantId)).thenReturn(Optional.empty());
        when(productStockRepository.findByProductIdAndTenantId(productId, tenantId)).thenReturn(Optional.empty());
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));
        when(productStockRepository.save(any(ProductStock.class))).thenAnswer(inv -> {
            ProductStock ps = inv.getArgument(0);
            ps.setId(UUID.randomUUID());
            return ps;
        });
        when(productStockEntryRepository.save(any(ProductStockEntry.class))).thenAnswer(inv -> inv.getArgument(0));

        ProductStockEntryResponse entry = inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder()
                        .productId(productId)
                        .quantity(6)
                        .unitCost(new BigDecimal("2.50"))
                        .build()
        );

        assertThat(entry.currentStock()).isEqualTo(10);
        assertThat(legacyProduct.getStock()).isEqualTo(10);
        assertThat(legacyProduct.getCost()).isEqualByComparingTo("2.50");

        assertThatThrownBy(() -> inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder().productId(productId).quantity(0).unitCost(BigDecimal.ONE).build()
        )).isInstanceOf(BadRequestException.class);

        assertThatThrownBy(() -> inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder().productId(productId).quantity(1).unitCost(new BigDecimal("-1.00")).build()
        )).isInstanceOf(BadRequestException.class);

        UUID unknownId = UUID.randomUUID();
        when(productRepository.findByIdAndTenantIdForUpdate(unknownId, tenantId)).thenReturn(Optional.empty());
        when(productRepository.findByIdAndTenantId(unknownId, tenantId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> inventoryService.registerStockEntry(
                tenantId,
                ProductStockEntryRequest.builder().productId(unknownId).quantity(1).unitCost(BigDecimal.ONE).build()
        )).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("getInventoryStatus y getStockEntries: devuelven estado acumulado e historial paginado")
    void getInventoryStatusAndEntriesReturnAccumulatedSummaries() {
        UUID productId = UUID.randomUUID();
        Category category = Category.builder().id(UUID.randomUUID()).name("Bebidas").build();
        Product product = Product.builder()
                .id(productId)
                .tenant(tenant)
                .category(category)
                .name("Chicha Morada")
                .cost(new BigDecimal("4.50"))
                .stock(12)
                .isAvailable(true)
                .build();

        ProductStock ps = ProductStock.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .product(product)
                .currentStock(12)
                .build();
        ps.setUpdatedAt(OffsetDateTime.now());

        ProductStockEntryRepository.ProductEntrySummaryProjection summary =
                new ProductStockEntryRepository.ProductEntrySummaryProjection() {
                    @Override public UUID getProductId() { return productId; }
                    @Override public Long getEntriesCount() { return 2L; }
                    @Override public BigDecimal getAccumulatedCost() { return new BigDecimal("131.00"); }
                };

        when(productRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(product), PageRequest.of(0, 20), 1));
        when(productStockRepository.findAllByTenantIdAndProductIdIn(eq(tenantId), eq(List.of(productId))))
                .thenReturn(List.of(ps));
        when(productStockEntryRepository.summarizeByTenantAndProductIds(eq(tenantId), eq(List.of(productId))))
                .thenReturn(List.of(summary));

        PageResponse<InventoryItemStatusResponse> statusPage = inventoryService.getInventoryStatus(
                tenantId, null, null, null, PageRequest.of(0, 20)
        );

        assertThat(statusPage.content()).hasSize(1);
        InventoryItemStatusResponse row = statusPage.content().getFirst();
        assertThat(row.productId()).isEqualTo(productId);
        assertThat(row.productName()).isEqualTo("Chicha Morada");
        assertThat(row.categoryName()).isEqualTo("Bebidas");
        assertThat(row.currentStock()).isEqualTo(12);
        assertThat(row.lastUnitCost()).isEqualByComparingTo("4.50");
        assertThat(row.totalEntriesCount()).isEqualTo(2L);
        assertThat(row.totalAccumulatedCost()).isEqualByComparingTo("131.00");

        assertThatThrownBy(() -> inventoryService.getStockEntries(
                tenantId,
                productId,
                LocalDate.of(2026, 11, 20),
                LocalDate.of(2026, 11, 10),
                PageRequest.of(0, 20)
        )).isInstanceOf(BadRequestException.class);
    }
}
