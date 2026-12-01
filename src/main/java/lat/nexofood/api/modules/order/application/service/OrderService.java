package lat.nexofood.api.modules.order.application.service;

import lat.nexofood.api.common.response.PageResponse;
import lat.nexofood.api.modules.order.application.dto.OrderDraft;
import lat.nexofood.api.modules.order.domain.BillingType;
import lat.nexofood.api.modules.order.domain.DeliveryType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.order.domain.OrderStatus;
import lat.nexofood.api.modules.order.web.dto.request.OrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.request.TableOrderCreateRequest;
import lat.nexofood.api.modules.order.web.dto.response.OrderResponse;
import lat.nexofood.api.modules.payment.domain.Payment;
import lat.nexofood.api.modules.store.domain.Tenant;
import lat.nexofood.api.modules.store.domain.TenantCustomer;
import org.springframework.data.domain.Pageable;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface OrderService {

    OrderResponse create(OrderCreateRequest request, UUID customerId);

    OrderResponse createTableOrder(UUID tenantId, TableOrderCreateRequest request);

    OrderResponse createFromResolvedCustomer(OrderCreateRequest request, String ruc, TenantCustomer customer);

    OrderDraft buildDraft(OrderCreateRequest request, String ruc, TenantCustomer customer);

    OrderDraft buildDraft(OrderCreateRequest request, BillingType billingType, String dni, String ruc, TenantCustomer customer);

    OrderDraft buildDraft(OrderCreateRequest request, BillingType billingType, String dni, String ruc, String businessName, String fiscalAddress, TenantCustomer customer);

    OrderDraft buildDraft(OrderCreateRequest request, BillingType billingType, String dni, String customerBillingName, String ruc, String businessName, String fiscalAddress, TenantCustomer customer);

    Order persistFromDraft(OrderDraft draft, Tenant tenant, TenantCustomer customer);

    default Order persistFromDraft(
            OrderDraft draft,
            Tenant tenant,
            TenantCustomer customer,
            boolean skipStockConsumption
    ) {
        return persistFromDraft(draft, tenant, customer);
    }

    Order createEntityFromApprovedPayment(Payment payment);

    OrderResponse createFromApprovedPayment(Payment payment);

    OrderResponse cancelByCustomer(String slug, UUID orderId, String reason);

    OrderResponse findByIdAndTenant(UUID orderId, UUID tenantId);

    List<OrderResponse> findAllByTenant(UUID tenantId);

    default PageResponse<OrderResponse> findByTenantPaginated(
            UUID tenantId,
            OrderStatus status,
            DeliveryType deliveryType,
            OffsetDateTime fromDate,
            OffsetDateTime toDate,
            Pageable pageable
    ) {
        return findByTenantPaginated(tenantId, status, deliveryType, fromDate, toDate, null, null, pageable);
    }

    PageResponse<OrderResponse> findByTenantPaginated(
            UUID tenantId,
            OrderStatus status,
            DeliveryType deliveryType,
            OffsetDateTime fromDate,
            OffsetDateTime toDate,
            OffsetDateTime deliveredFrom,
            String search,
            Pageable pageable
    );

    List<OrderResponse> getKitchenOrders(UUID tenantId);

    List<OrderResponse> getMyAssignedDeliveries(UUID tenantId, OrderStatus status);

    PageResponse<OrderResponse> getMyOrdersBySlug(String slug, Pageable pageable);

    OrderResponse getMyOrderDetailBySlug(String slug, UUID orderId);

    OrderResponse updateStatus(UUID tenantId, UUID orderId, OrderStatus newStatus);

    OrderResponse releasePendingOrder(UUID tenantId, UUID orderId);

    int releaseExpiredPendingOrdersForTenant(UUID tenantId, OffsetDateTime cutoff);

    void cancelPendingOrderFromRefund(Order order);

    OrderResponse assignDeliveryStaff(UUID tenantId, UUID orderId, UUID deliveryStaffUserId);
}
