package lat.nexofood.api.modules.catalog.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceConflictException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.modules.catalog.domain.Category;
import lat.nexofood.api.modules.catalog.domain.Product;
import lat.nexofood.api.modules.catalog.domain.ProductPrice;
import lat.nexofood.api.modules.catalog.domain.Tax;
import lat.nexofood.api.modules.catalog.infrastructure.repository.CategoryRepository;
import lat.nexofood.api.modules.catalog.infrastructure.repository.ProductRepository;
import lat.nexofood.api.modules.catalog.infrastructure.repository.TaxRepository;
import lat.nexofood.api.modules.catalog.web.dto.request.ProductPriceRequest;
import lat.nexofood.api.modules.catalog.web.dto.request.ProductRequest;
import lat.nexofood.api.modules.catalog.web.dto.response.ProductResponse;
import lat.nexofood.api.modules.catalog.web.mapper.ProductMapper;
import lat.nexofood.api.modules.catalog.web.mapper.ProductPriceMapper;
import lat.nexofood.api.modules.inventory.domain.ProductStock;
import lat.nexofood.api.modules.inventory.infrastructure.repository.ProductStockRepository;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.infrastructure.repository.TenantRepository;
import lat.nexofood.api.modules.subscription.application.service.guard.SubscriptionGuard;
import lat.nexofood.api.modules.subscription.domain.SubscriptionPlan;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;
    @Mock
    private TenantRepository tenantRepository;
    @Mock
    private CategoryRepository categoryRepository;
    @Mock
    private TaxRepository taxRepository;
    @Mock
    private SubscriptionGuard subscriptionGuard;
    @Mock
    private ProductStockRepository productStockRepository;

    private ProductServiceImpl productService;
    private Tenant tenant;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        GetBasePriceService basePriceService = new GetBasePriceService();
        GetEffectivePriceRuleService effectiveRuleService = new GetEffectivePriceRuleService(basePriceService);
        CalculateProductPriceService calculatePriceService = new CalculateProductPriceService(effectiveRuleService);
        ProductPricingService pricingService = new ProductPricingServiceImpl(
                calculatePriceService, basePriceService, effectiveRuleService
        );
        ProductMapper productMapper = new ProductMapper(new ProductPriceMapper(), pricingService);

        productService = new ProductServiceImpl(
                productRepository,
                tenantRepository,
                categoryRepository,
                taxRepository,
                productMapper,
                subscriptionGuard,
                null,
                productStockRepository
        );

        tenantId = UUID.randomUUID();
        tenant = Tenant.builder().id(tenantId).name("Burger Bros").build();
    }

    @Test
    @DisplayName("create: respeta el límite maxProducts del plan de suscripción")
    void createProductEnforcesSubscriptionMaxProductsLimit() {
        SubscriptionPlan plan = SubscriptionPlan.builder()
                .id(UUID.randomUUID())
                .name("Plan Básico")
                .maxProducts(2)
                .build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(subscriptionGuard.getLimits(tenantId)).thenReturn(plan);
        when(productRepository.countByTenantId(tenantId)).thenReturn(2L);

        ProductRequest request = ProductRequest.builder()
                .name("Hamburguesa Especial")
                .price(new BigDecimal("22.00"))
                .build();

        BadRequestException ex = assertThrows(BadRequestException.class, () -> productService.create(tenantId, request));
        assertTrue(ex.getMessage().contains("límite máximo de productos"));
        verify(productRepository, never()).save(any());
    }

    @Test
    @DisplayName("create: crea el producto con precio base e impuesto activo")
    void createProductSuccessfully() {
        UUID categoryId = UUID.randomUUID();
        UUID taxId = UUID.randomUUID();

        SubscriptionPlan plan = SubscriptionPlan.builder().maxProducts(50).build();
        Category category = Category.builder().id(categoryId).tenant(tenant).name("Clásicas").build();
        Tax tax = Tax.builder().id(taxId).tenant(tenant).name("IGV 18%").rate(new BigDecimal("18.00")).isInclusive(true).isActive(true).build();

        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(subscriptionGuard.getLimits(tenantId)).thenReturn(plan);
        when(productRepository.countByTenantId(tenantId)).thenReturn(5L);
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId)).thenReturn(Optional.of(category));
        when(taxRepository.findByIdAndTenantId(taxId, tenantId)).thenReturn(Optional.of(tax));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });

        ProductRequest request = ProductRequest.builder()
                .categoryId(categoryId)
                .taxId(taxId)
                .name("Royal Burger")
                .description("Con huevo y queso")
                .price(new BigDecimal("24.50"))
                .cost(new BigDecimal("12.00"))
                .stock(25)
                .isAvailable(true)
                .build();

        ProductResponse response = productService.create(tenantId, request);

        assertNotNull(response.id());
        assertEquals("Royal Burger", response.name());
        assertEquals(new BigDecimal("24.50"), response.price());
        assertEquals(new BigDecimal("24.50"), response.basePrice());
        // En creación se ignora stock y cost enviados: inicia con 0 y 0.00, y crea fila en product_stock
        assertEquals(0, response.stock());
        assertEquals(new BigDecimal("0.00"), response.cost());
        assertEquals("Clásicas", response.categoryName());
        assertEquals("IGV 18%", response.taxName());
        verify(productStockRepository).save(argThat((ProductStock ps) ->
                ps.getCurrentStock() != null && ps.getCurrentStock() == 0 && ps.getProduct() != null
        ));
    }

    @Test
    @DisplayName("create: siempre inicializa stock en 0 y costo en 0.00 aunque no se envíen o se envíen otros valores")
    void createProductDefaultsStockAndCostToZero() {
        SubscriptionPlan plan = SubscriptionPlan.builder().maxProducts(50).build();
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(subscriptionGuard.getLimits(tenantId)).thenReturn(plan);
        when(productRepository.countByTenantId(tenantId)).thenReturn(0L);
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(UUID.randomUUID());
            return p;
        });

        ProductRequest defaultStockReq = ProductRequest.builder()
                .name("Agua Sin Gas")
                .price(new BigDecimal("5.00"))
                .build();

        ProductResponse created = productService.create(tenantId, defaultStockReq);
        assertEquals(0, created.stock());
        assertEquals(new BigDecimal("0.00"), created.cost());

        ProductRequest ignoredValuesReq = ProductRequest.builder()
                .name("Gaseosa")
                .price(new BigDecimal("6.00"))
                .stock(50)
                .cost(new BigDecimal("3.50"))
                .build();

        ProductResponse secondCreated = productService.create(tenantId, ignoredValuesReq);
        assertEquals(0, secondCreated.stock());
        assertEquals(new BigDecimal("0.00"), secondCreated.cost());
    }

    @Test
    @DisplayName("update y updateStock: actualizan o preservan el stock y rechazan valores negativos")
    void updateAndUpdateStockWorkCorrectly() {
        UUID productId = UUID.randomUUID();
        Product existing = Product.builder()
                .id(productId)
                .tenant(tenant)
                .name("Pizza Pepperoni")
                .stock(12)
                .isAvailable(true)
                .prices(new ArrayList<>(List.of(
                        ProductPrice.builder().name("Precio Base").price(new BigDecimal("35.00")).isBase(true).isActive(true).build()
                )))
                .build();

        when(productRepository.findByIdAndTenantIdForUpdate(productId, tenantId)).thenReturn(Optional.of(existing));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        // Si no se envía stock en PUT, se preserva el stock actual (12)
        ProductResponse preserved = productService.update(tenantId, productId, ProductRequest.builder()
                .name("Pizza Pepperoni Grande")
                .price(new BigDecimal("38.00"))
                .build());
        assertEquals(12, preserved.stock());

        // Si se envía stock en PUT, se actualiza al nuevo valor
        ProductResponse updated = productService.update(tenantId, productId, ProductRequest.builder()
                .name("Pizza Pepperoni Grande")
                .price(new BigDecimal("38.00"))
                .stock(18)
                .build());
        assertEquals(18, updated.stock());

        // Endpoint dedicado PATCH /stock
        ProductResponse stockUpdated = productService.updateStock(tenantId, productId, 40);
        assertEquals(40, stockUpdated.stock());

        assertThrows(BadRequestException.class, () -> productService.updateStock(tenantId, productId, -1));
    }

    @Test
    @DisplayName("create: rechaza múltiples precios base activos en la creación")
    void createProductRejectsMultipleBasePrices() {
        SubscriptionPlan plan = SubscriptionPlan.builder().maxProducts(50).build();
        when(tenantRepository.findById(tenantId)).thenReturn(Optional.of(tenant));
        when(subscriptionGuard.getLimits(tenantId)).thenReturn(plan);
        when(productRepository.countByTenantId(tenantId)).thenReturn(0L);

        ProductRequest request = ProductRequest.builder()
                .name("Producto Inválido")
                .price(new BigDecimal("15.00"))
                .prices(List.of(
                        ProductPriceRequest.builder()
                                .name("Otro Base")
                                .price(new BigDecimal("18.00"))
                                .isBase(true)
                                .isActive(true)
                                .build()
                ))
                .build();

        assertThrows(ResourceConflictException.class, () -> productService.create(tenantId, request));
    }

    @Test
    @DisplayName("toggleAvailability y delete (soft): actualizan isAvailable correctamente")
    void toggleAvailabilityAndSoftDelete() {
        UUID productId = UUID.randomUUID();
        Product product = Product.builder()
                .id(productId)
                .tenant(tenant)
                .name("Papas Fritas")
                .isAvailable(true)
                .prices(new ArrayList<>(List.of(
                        ProductPrice.builder().name("Precio Base").price(new BigDecimal("9.00")).isBase(true).isActive(true).build()
                )))
                .build();

        when(productRepository.findByIdAndTenantId(productId, tenantId)).thenReturn(Optional.of(product));
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        ProductResponse toggled = productService.toggleAvailability(tenantId, productId, false);
        assertFalse(toggled.isAvailable());

        productService.toggleAvailability(tenantId, productId, true);
        assertTrue(product.getIsAvailable());

        productService.delete(tenantId, productId);
        assertFalse(product.getIsAvailable());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("findAllByTenant paginado: filtra por categoría, disponibilidad y stock con Specification")
    void findPaginatedProductsWithFilters() {
        UUID categoryId = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 10);

        Product product = Product.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .name("Cheeseburger")
                .stock(15)
                .isAvailable(true)
                .prices(List.of(ProductPrice.builder().name("Base").price(new BigDecimal("19.00")).isBase(true).isActive(true).build()))
                .build();

        when(productRepository.findAll(any(Specification.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(product), pageable, 1));

        PageResponse<ProductResponse> pageResponse = productService.findAllByTenant(
                tenantId, categoryId, true, true, pageable
        );

        assertEquals(1, pageResponse.totalElements());
        assertEquals("Cheeseburger", pageResponse.content().getFirst().name());
        assertEquals(15, pageResponse.content().getFirst().stock());
        verify(productRepository).findAll(any(Specification.class), eq(pageable));
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("findAllByTenant paginado: cuando ordena por price, despoja el sort de Pageable para evitar PropertyReferenceException")
    void findPaginatedProductsSortedByPriceStripsPriceSortFromPageable() {
        Pageable requestedPageable = PageRequest.of(0, 10, org.springframework.data.domain.Sort.by("price").ascending());
        Pageable expectedPageable = PageRequest.of(0, 10, org.springframework.data.domain.Sort.unsorted());

        Product product = Product.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .name("Cheeseburger")
                .stock(15)
                .isAvailable(true)
                .prices(List.of(ProductPrice.builder().name("Base").price(new BigDecimal("19.00")).isBase(true).isActive(true).build()))
                .build();

        when(productRepository.findAll(any(Specification.class), eq(expectedPageable)))
                .thenReturn(new PageImpl<>(List.of(product), expectedPageable, 1));

        PageResponse<ProductResponse> pageResponse = productService.findAllByTenant(
                tenantId, null, null, null, requestedPageable
        );

        assertEquals(1, pageResponse.totalElements());
        verify(productRepository).findAll(any(Specification.class), eq(expectedPageable));
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("findAllByTenant: calcula margin y marginPercentage descontando impuesto cuando taxInclusive es true")
    void findAllCalculatesNetMarginWithInclusiveTax() {
        Pageable pageable = PageRequest.of(0, 10);
        Tax igvInclusive = Tax.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .name("IGV 18%")
                .rate(new BigDecimal("18.00"))
                .isInclusive(true)
                .isActive(true)
                .build();

        // price = 25.00, taxInclusive = true (18%) -> neto = 21.19, cost = 10.00 -> margin = 11.19, marginPercentage = 52.81
        Product productWithInclusiveTax = Product.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .tax(igvInclusive)
                .name("Bowl Especial")
                .cost(new BigDecimal("10.00"))
                .stock(10)
                .isAvailable(true)
                .prices(List.of(ProductPrice.builder()
                        .name("Precio Base")
                        .price(new BigDecimal("25.00"))
                        .isBase(true)
                        .isActive(true)
                        .build()))
                .build();

        when(productRepository.findAll(any(Specification.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(productWithInclusiveTax), pageable, 1));

        PageResponse<ProductResponse> pageResponse = productService.findAllByTenant(
                tenantId, null, null, null, pageable
        );

        ProductResponse item = pageResponse.content().getFirst();
        assertEquals(new BigDecimal("25.00"), item.price());
        assertEquals(new BigDecimal("10.00"), item.cost());
        assertEquals(new BigDecimal("11.19"), item.margin());
        assertEquals(new BigDecimal("52.81"), item.marginPercentage());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("findAllByTenant: calcula margin sin descontar impuesto cuando taxInclusive es false y evita división por cero")
    void findAllCalculatesMarginWithoutInclusiveTaxAndHandlesZeroPrice() {
        Pageable pageable = PageRequest.of(0, 10);
        Tax taxExclusive = Tax.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .name("IGV 18%")
                .rate(new BigDecimal("18.00"))
                .isInclusive(false)
                .isActive(true)
                .build();

        Product exclusiveProduct = Product.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .tax(taxExclusive)
                .name("Pizza")
                .cost(new BigDecimal("60.00"))
                .stock(5)
                .isAvailable(true)
                .prices(List.of(ProductPrice.builder()
                        .name("Precio Base")
                        .price(new BigDecimal("100.00"))
                        .isBase(true)
                        .isActive(true)
                        .build()))
                .build();

        Product zeroPriceProduct = Product.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .name("Muestra Gratis")
                .cost(new BigDecimal("10.00"))
                .stock(5)
                .isAvailable(true)
                .prices(List.of(ProductPrice.builder()
                        .name("Precio Base")
                        .price(new BigDecimal("0.00"))
                        .isBase(true)
                        .isActive(true)
                        .build()))
                .build();

        when(productRepository.findAll(any(Specification.class), eq(pageable)))
                .thenReturn(new PageImpl<>(List.of(exclusiveProduct, zeroPriceProduct), pageable, 2));

        PageResponse<ProductResponse> pageResponse = productService.findAllByTenant(
                tenantId, null, null, null, pageable
        );

        ProductResponse exclusiveItem = pageResponse.content().get(0);
        assertEquals(new BigDecimal("40.00"), exclusiveItem.margin());
        assertEquals(new BigDecimal("40.00"), exclusiveItem.marginPercentage());

        ProductResponse zeroItem = pageResponse.content().get(1);
        assertEquals(new BigDecimal("-10.00"), zeroItem.margin());
        assertEquals(new BigDecimal("0.00"), zeroItem.marginPercentage());
    }
}
