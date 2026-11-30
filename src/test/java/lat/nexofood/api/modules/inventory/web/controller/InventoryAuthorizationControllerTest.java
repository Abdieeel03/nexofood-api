package lat.nexofood.api.modules.inventory.web.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import lat.nexofood.api.common.exception.GlobalExceptionHandler;
import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.inventory.application.service.InventoryService;
import lat.nexofood.api.modules.inventory.web.dto.request.ProductStockEntryRequest;
import lat.nexofood.api.modules.inventory.web.dto.response.BulkReleaseReservationsResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.InventoryItemStatusResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.ProductStockEntryResponse;
import lat.nexofood.api.modules.inventory.web.dto.response.StockReservationResponse;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PageableHandlerMethodArgumentResolver;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.expression.method.DefaultMethodSecurityExpressionHandler;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.authorization.method.PreAuthorizeAuthorizationManager;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(SpringExtension.class)
class InventoryAuthorizationControllerTest {

    private InventoryService inventoryService;
    private TenantAccessService tenantAccessService;
    private InventoryController proxiedController;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        inventoryService = mock(InventoryService.class);
        tenantAccessService = mock(TenantAccessService.class);

        StaticApplicationContext appContext = new StaticApplicationContext();
        appContext.getBeanFactory().registerSingleton("tenantAccess", tenantAccessService);
        appContext.refresh();

        DefaultMethodSecurityExpressionHandler expressionHandler = new DefaultMethodSecurityExpressionHandler();
        expressionHandler.setApplicationContext(appContext);

        PreAuthorizeAuthorizationManager authorizationManager = new PreAuthorizeAuthorizationManager();
        authorizationManager.setExpressionHandler(expressionHandler);

        AuthorizationManagerBeforeMethodInterceptor interceptor =
                AuthorizationManagerBeforeMethodInterceptor.preAuthorize(authorizationManager);

        AspectJProxyFactory factory = new AspectJProxyFactory(new InventoryController(inventoryService));
        factory.setProxyTargetClass(true);
        factory.addAdvice(interceptor);
        proxiedController = factory.getProxy();

        mockMvc = MockMvcBuilders.standaloneSetup(proxiedController)
                .setCustomArgumentResolvers(new PageableHandlerMethodArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("InventoryController: restringe GET /, POST /entries y GET /entries solo a OWNER o ADMIN")
    void inventoryControllerEnforcesOwnerOrAdminRole() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        when(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN))
                .thenReturn(false);

        ProductStockEntryRequest req = ProductStockEntryRequest.builder()
                .productId(productId)
                .quantity(10)
                .unitCost(new BigDecimal("7.50"))
                .notes("Lote nuevo")
                .build();

        assertThrows(AccessDeniedException.class, () ->
                proxiedController.getInventory(tenantId, null, null, null, PageRequest.of(0, 20))
        );
        assertThrows(AccessDeniedException.class, () ->
                proxiedController.registerStockEntry(tenantId, req)
        );
        assertThrows(AccessDeniedException.class, () ->
                proxiedController.getStockEntries(tenantId, null, null, null, PageRequest.of(0, 20))
        );
        UUID paymentId = UUID.randomUUID();
        assertThrows(AccessDeniedException.class, () ->
                proxiedController.getReservations(tenantId)
        );
        assertThrows(AccessDeniedException.class, () ->
                proxiedController.releaseReservation(tenantId, paymentId)
        );
        assertThrows(AccessDeniedException.class, () ->
                proxiedController.releaseReservations(tenantId, true)
        );

        when(tenantAccessService.hasAnyRole(tenantId, TenantStaffRole.OWNER, TenantStaffRole.ADMIN))
                .thenReturn(true);

        when(inventoryService.getInventoryStatus(eq(tenantId), any(), any(), any(), any())).thenReturn(
                PageResponse.<InventoryItemStatusResponse>builder()
                        .content(List.of(InventoryItemStatusResponse.builder()
                                .productId(productId)
                                .productName("Burger")
                                .currentStock(10)
                                .lastUnitCost(new BigDecimal("7.50"))
                                .totalEntriesCount(1L)
                                .totalAccumulatedCost(new BigDecimal("75.00"))
                                .reservedQuantity(2)
                                .build()))
                        .page(0)
                        .size(20)
                        .totalElements(1)
                        .totalPages(1)
                        .first(true)
                        .last(true)
                        .build()
        );
        when(inventoryService.registerStockEntry(eq(tenantId), any())).thenReturn(
                ProductStockEntryResponse.builder()
                        .id(UUID.randomUUID())
                        .tenantId(tenantId)
                        .productId(productId)
                        .productName("Burger")
                        .quantity(10)
                        .unitCost(new BigDecimal("7.50"))
                        .totalCost(new BigDecimal("75.00"))
                        .currentStock(10)
                        .build()
        );
        when(inventoryService.getStockEntries(eq(tenantId), any(), any(), any(), any())).thenReturn(
                PageResponse.<ProductStockEntryResponse>builder()
                        .content(List.of())
                        .page(0)
                        .size(20)
                        .totalElements(0)
                        .totalPages(0)
                        .first(true)
                        .last(true)
                        .build()
        );

        when(inventoryService.getStockReservations(tenantId)).thenReturn(List.of(
                StockReservationResponse.builder()
                        .paymentId(paymentId)
                        .mpOrderId("MP-1")
                        .totalAmount(new BigDecimal("20.00"))
                        .currency("PEN")
                        .expired(false)
                        .items(List.of())
                        .build()
        ));
        when(inventoryService.releaseStockReservation(tenantId, paymentId)).thenReturn(
                StockReservationResponse.builder()
                        .paymentId(paymentId)
                        .mpOrderId("MP-1")
                        .totalAmount(new BigDecimal("20.00"))
                        .currency("PEN")
                        .expired(false)
                        .items(List.of())
                        .build()
        );
        when(inventoryService.releaseStockReservations(tenantId, true)).thenReturn(
                BulkReleaseReservationsResponse.builder()
                        .releasedCount(1)
                        .restoredUnits(2)
                        .build()
        );

        mockMvc.perform(get("/api/v1/tenants/" + tenantId + "/inventory"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].currentStock").value(10))
                .andExpect(jsonPath("$.data.content[0].totalAccumulatedCost").value(75.00))
                .andExpect(jsonPath("$.data.content[0].reservedQuantity").value(2));

        mockMvc.perform(post("/api/v1/tenants/" + tenantId + "/inventory/entries")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.totalCost").value(75.00));

        mockMvc.perform(get("/api/v1/tenants/" + tenantId + "/inventory/entries")
                        .queryParam("fromDate", "2026-11-01")
                        .queryParam("toDate", "2026-11-30"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        mockMvc.perform(get("/api/v1/tenants/" + tenantId + "/inventory/reservations"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].paymentId").value(paymentId.toString()));

        mockMvc.perform(post("/api/v1/tenants/" + tenantId + "/inventory/reservations/" + paymentId + "/release"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.paymentId").value(paymentId.toString()));

        mockMvc.perform(post("/api/v1/tenants/" + tenantId + "/inventory/reservations/release")
                        .queryParam("onlyExpired", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.releasedCount").value(1))
                .andExpect(jsonPath("$.data.restoredUnits").value(2));
    }
}
