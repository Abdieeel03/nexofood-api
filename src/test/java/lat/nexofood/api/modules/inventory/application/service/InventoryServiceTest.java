package lat.nexofood.api.modules.inventory.application.service;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.common.exception.ResourceNotFoundException;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.modules.catalog.application.service.ProductStockService;
import lat.nexofood.api.modules.catalog.domain.Category;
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
import lat.nexofood.api.modules.inventory.web.dto.response.StockReservationResponse;
import lat.nexofood.api.modules.notification.application.service.NotificationService;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.application.dto.OrderDraftItem;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.payment.application.service.MercadoPagoOAuthService;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.payment.domain.PaymentStatus;
import lat.nexofood.api.modules.payment.infrastructure.mercadopago.MercadoPagoClient;
import lat.nexofood.api.modules.payment.infrastructure.repository.PaymentRepository;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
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
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private ProductStockService productStockService;
    @Mock
    private UserRepository userRepository;
    @Mock
    private MercadoPagoClient mercadoPagoClient;
    @Mock
    private MercadoPagoOAuthService mercadoPagoOAuthService;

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
                notificationService,
                paymentRepository,
                productStockService,
                userRepository,
                mercadoPagoClient,
                mercadoPagoOAuthService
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

        Payment activeReservation = Payment.builder()
                .id(UUID.randomUUID())
                .tenant(tenant)
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(null)
                .checkoutSnapshot(OrderDraft.builder()
                        .tenantId(tenantId)
                        .items(List.of(OrderDraftItem.builder()
                                .productId(productId)
                                .productName("Chicha Morada")
                                .quantity(4)
                                .unitPrice(new BigDecimal("8.00"))
                                .build()))
                        .build())
                .build();
        when(paymentRepository.findActiveStockReservations(tenantId)).thenReturn(List.of(activeReservation));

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
        assertThat(row.reservedQuantity()).isEqualTo(4);

        assertThatThrownBy(() -> inventoryService.getStockEntries(
                tenantId,
                productId,
                LocalDate.of(2026, 11, 20),
                LocalDate.of(2026, 11, 10),
                PageRequest.of(0, 20)
        )).isInstanceOf(BadRequestException.class);
    }

    @Test
    @DisplayName("getStockReservations: lista reservas activas ordenadas con datos de cliente y fallback de nombre de producto")
    void getStockReservationsListsActiveReservationsWithCustomerAndProductFallback() {
        UUID customerId = UUID.randomUUID();
        UUID productWithSnapshotName = UUID.randomUUID();
        UUID productMissingSnapshotName = UUID.randomUUID();
        UUID paymentId = UUID.randomUUID();

        User customer = User.builder()
                .id(customerId)
                .fullName("Ana López")
                .email("ana@example.com")
                .phone("+51999111222")
                .build();

        Product fallbackProduct = Product.builder()
                .id(productMissingSnapshotName)
                .tenant(tenant)
                .name("Papas Fritas")
                .build();

        OrderDraft draft = OrderDraft.builder()
                .tenantId(tenantId)
                .customerUserId(customerId)
                .total(new BigDecimal("42.00"))
                .items(List.of(
                        OrderDraftItem.builder()
                                .productId(productWithSnapshotName)
                                .productName("Burger Clásica")
                                .quantity(2)
                                .unitPrice(new BigDecimal("15.00"))
                                .build(),
                        OrderDraftItem.builder()
                                .productId(productMissingSnapshotName)
                                .productName(" ")
                                .quantity(1)
                                .unitPrice(new BigDecimal("12.00"))
                                .build()
                ))
                .build();

        OffsetDateTime createdAt = OffsetDateTime.now().minusMinutes(40);
        OffsetDateTime expiresAt = OffsetDateTime.now().minusMinutes(10);

        Payment activePayment = Payment.builder()
                .id(paymentId)
                .tenant(tenant)
                .customerId(customerId)
                .mpOrderId("ORD-MP-123")
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(null)
                .amount(new BigDecimal("42.00"))
                .currency("PEN")
                .expiresAt(expiresAt)
                .checkoutSnapshot(draft)
                .build();
        activePayment.setCreatedAt(createdAt);

        when(paymentRepository.findActiveStockReservations(tenantId)).thenReturn(List.of(activePayment));
        when(userRepository.findAllById(any())).thenReturn(List.of(customer));
        when(productRepository.findAllById(any())).thenReturn(List.of(fallbackProduct));

        List<StockReservationResponse> reservations = inventoryService.getStockReservations(tenantId);

        assertThat(reservations).hasSize(1);
        StockReservationResponse dto = reservations.getFirst();
        assertThat(dto.paymentId()).isEqualTo(paymentId);
        assertThat(dto.mpOrderId()).isEqualTo("ORD-MP-123");
        assertThat(dto.customerName()).isEqualTo("Ana López");
        assertThat(dto.customerEmail()).isEqualTo("ana@example.com");
        assertThat(dto.customerPhone()).isEqualTo("+51999111222");
        assertThat(dto.totalAmount()).isEqualByComparingTo("42.00");
        assertThat(dto.currency()).isEqualTo("PEN");
        assertThat(dto.createdAt()).isEqualTo(createdAt);
        assertThat(dto.expiresAt()).isEqualTo(expiresAt);
        assertThat(dto.expired()).isTrue();
        assertThat(dto.items()).hasSize(2);
        assertThat(dto.items().get(0).productName()).isEqualTo("Burger Clásica");
        assertThat(dto.items().get(1).productName()).isEqualTo("Papas Fritas");
    }

    @Test
    @DisplayName("releaseStockReservation: restaura stock, pasa pago a CANCELED con stockReserved=false aunque falle MP")
    void releaseStockReservationRestoresStockAndCancelsPaymentEvenIfMpFails() {
        UUID paymentId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID customerId = UUID.randomUUID();
        tenant.setMpAccessToken("seller-token-123");

        Payment payment = Payment.builder()
                .id(paymentId)
                .tenant(tenant)
                .customerId(customerId)
                .mpOrderId("ORD-MP-FAIL")
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(null)
                .amount(new BigDecimal("30.00"))
                .currency("PEN")
                .expiresAt(OffsetDateTime.now().plusMinutes(15))
                .checkoutSnapshot(OrderDraft.builder()
                        .tenantId(tenantId)
                        .customerUserId(customerId)
                        .items(List.of(OrderDraftItem.builder()
                                .productId(productId)
                                .productName("Burger Doble")
                                .quantity(3)
                                .unitPrice(new BigDecimal("10.00"))
                                .build()))
                        .build())
                .build();

        when(paymentRepository.findByIdForUpdate(paymentId)).thenReturn(Optional.of(payment));
        when(mercadoPagoOAuthService.getValidAccessToken(tenant)).thenReturn("seller-token-123");
        doThrow(new RuntimeException("MP sandbox timeout"))
                .when(mercadoPagoClient).cancelOrder(eq("seller-token-123"), anyString(), eq("ORD-MP-FAIL"));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findAllById(any())).thenReturn(List.of());

        StockReservationResponse response = inventoryService.releaseStockReservation(tenantId, paymentId);

        verify(productStockService).restoreStock(tenantId, Map.of(productId, 3));
        verify(paymentRepository).save(payment);
        assertThat(payment.getStockReserved()).isFalse();
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
        assertThat(payment.getStatusDetail()).isEqualTo("released_by_merchant");
        assertThat(response.paymentId()).isEqualTo(paymentId);
        assertThat(response.items()).hasSize(1);
    }

    @Test
    @DisplayName("releaseStockReservation: lanza BadRequestException si la reserva ya fue procesada o liberada")
    void releaseStockReservationGuardsAlreadyReleasedOrLinkedOrder() {
        UUID releasedPaymentId = UUID.randomUUID();
        Payment alreadyReleased = Payment.builder()
                .id(releasedPaymentId)
                .tenant(tenant)
                .status(PaymentStatus.CANCELED)
                .stockReserved(false)
                .order(null)
                .build();
        when(paymentRepository.findByIdForUpdate(releasedPaymentId)).thenReturn(Optional.of(alreadyReleased));

        assertThatThrownBy(() -> inventoryService.releaseStockReservation(tenantId, releasedPaymentId))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Esta reserva ya fue procesada o liberada.");

        UUID linkedPaymentId = UUID.randomUUID();
        Payment linkedToOrder = Payment.builder()
                .id(linkedPaymentId)
                .tenant(tenant)
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(Order.builder().id(UUID.randomUUID()).build())
                .build();
        when(paymentRepository.findByIdForUpdate(linkedPaymentId)).thenReturn(Optional.of(linkedToOrder));

        assertThatThrownBy(() -> inventoryService.releaseStockReservation(tenantId, linkedPaymentId))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Esta reserva ya fue procesada o liberada.");

        verify(productStockService, never()).restoreStock(any(), any());
    }

    @Test
    @DisplayName("releaseStockReservations: con onlyExpired=true libera solo reservas vencidas y retorna conteo y unidades")
    void releaseStockReservationsWithOnlyExpiredReleasesOnlyExpired() {
        UUID expiredId = UUID.randomUUID();
        UUID activeId = UUID.randomUUID();
        UUID productA = UUID.randomUUID();
        UUID productB = UUID.randomUUID();

        Payment expiredPayment = Payment.builder()
                .id(expiredId)
                .tenant(tenant)
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(null)
                .expiresAt(OffsetDateTime.now().minusMinutes(5))
                .checkoutSnapshot(OrderDraft.builder()
                        .tenantId(tenantId)
                        .items(List.of(
                                OrderDraftItem.builder().productId(productA).productName("A").quantity(2).build(),
                                OrderDraftItem.builder().productId(productB).productName("B").quantity(3).build()
                        ))
                        .build())
                .build();

        Payment nonExpiredPayment = Payment.builder()
                .id(activeId)
                .tenant(tenant)
                .status(PaymentStatus.PENDING)
                .stockReserved(true)
                .order(null)
                .expiresAt(OffsetDateTime.now().plusMinutes(20))
                .checkoutSnapshot(OrderDraft.builder()
                        .tenantId(tenantId)
                        .items(List.of(
                                OrderDraftItem.builder().productId(productA).productName("A").quantity(1).build()
                        ))
                        .build())
                .build();

        when(paymentRepository.findActiveStockReservations(tenantId))
                .thenReturn(List.of(expiredPayment, nonExpiredPayment));
        when(paymentRepository.findByIdForUpdate(expiredId)).thenReturn(Optional.of(expiredPayment));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        BulkReleaseReservationsResponse result = inventoryService.releaseStockReservations(tenantId, true);

        assertThat(result.releasedCount()).isEqualTo(1);
        assertThat(result.restoredUnits()).isEqualTo(5);
        verify(productStockService).restoreStock(tenantId, Map.of(productA, 2, productB, 3));
        verify(paymentRepository, never()).findByIdForUpdate(activeId);
        assertThat(expiredPayment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
        assertThat(expiredPayment.getStockReserved()).isFalse();
        assertThat(nonExpiredPayment.getStatus()).isEqualTo(PaymentStatus.PENDING);
        assertThat(nonExpiredPayment.getStockReserved()).isTrue();
    }
}
