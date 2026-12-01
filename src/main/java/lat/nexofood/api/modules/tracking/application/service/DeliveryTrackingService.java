package lat.nexofood.api.modules.tracking.application.service;

import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.tracking.web.dto.request.DriverLocationUpdateRequest;
import lat.nexofood.api.modules.tracking.web.dto.request.TrackingWebhookLocationRequest;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryEstimateResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.DeliveryTrackingResponse;
import lat.nexofood.api.modules.tracking.web.dto.response.TrackingStreamTicketResponse;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.UUID;

public interface DeliveryTrackingService {

    /**
     * Registra un ping de coordenadas GPS enviado por el repartidor asignado a un pedido en estado EN_CAMINO,
     * recalcula el ETA restante hacia el domicilio del cliente y actualiza la sesión activa.
     */
    DeliveryTrackingResponse updateDriverLocation(UUID tenantId, UUID orderId, DriverLocationUpdateRequest request);

    /**
     * Obtiene el estado de rastreo completo de un pedido para el personal del restaurante
     * (opcionalmente incluyendo el historial de puntos del recorrido).
     */
    DeliveryTrackingResponse getOrderTrackingForStaff(UUID tenantId, UUID orderId, boolean includeHistory);

    /**
     * Obtiene el estado de rastreo de un pedido para el repartidor asignado (o OWNER/ADMIN/SUPERADMIN).
     */
    DeliveryTrackingResponse getOrderTrackingForDriver(UUID tenantId, UUID orderId, boolean includeHistory);

    /**
     * Lista todas las entregas en curso (activas) del restaurante con la última posición de cada repartidor.
     */
    List<DeliveryTrackingResponse> getActiveTrackingsByTenant(UUID tenantId);

    /**
     * Obtiene el estado de rastreo de un pedido para el cliente propietario en el storefront.
     * Solo expone las coordenadas en vivo del repartidor mientras el pedido se encuentra EN_CAMINO.
     */
    DeliveryTrackingResponse getOrderTrackingForCustomer(String slug, UUID orderId);

    /**
     * Calcula una estimación pública de cobertura, tarifa de envío, distancia y ETA entre la tienda
     * y unas coordenadas dadas antes de realizar el checkout.
     */
    DeliveryEstimateResponse estimateDeliveryBySlug(String slug, Double latitude, Double longitude);

    /**
     * Igual que {@link #estimateDeliveryBySlug(String, Double, Double)} pero considerando
     * el subtotal de ítems para evaluar si aplica envío gratis por monto mínimo.
     */
    default DeliveryEstimateResponse estimateDeliveryBySlug(
            String slug,
            Double latitude,
            Double longitude,
            java.math.BigDecimal subtotal
    ) {
        return estimateDeliveryBySlug(slug, latitude, longitude);
    }

    /**
     * Inicializa o reactiva la sesión de rastreo cuando el pedido pasa a EN_CAMINO
     * (posicionando inicialmente al repartidor en la ubicación de la tienda si aún no hay pings).
     */
    void onOrderDispatched(Order order);

    /**
     * Cierra la sesión de rastreo cuando el pedido pasa a ENTREGADO o CANCELADO.
     */
    void onOrderClosed(Order order);

    /**
     * Difunde por SSE el estado actualizado del pedido o del repartidor (orderStatus / deliveryStatus).
     */
    default void broadcastOrderState(Order order) {
    }

    /**
     * Procesa un ping de ubicación recibido vía webhook externo (autenticado por X-Tracking-Secret o Bearer JWT)
     * y lo difunde por SSE inmediatamente.
     */
    DeliveryTrackingResponse updateDriverLocationFromWebhook(
            TrackingWebhookLocationRequest request,
            String trackingSecret
    );

    /**
     * Emite un ticket SSE temporal de un solo uso para suscribirse al stream de flota del restaurante.
     */
    TrackingStreamTicketResponse issueTenantStreamTicket(UUID tenantId);

    /**
     * Suscribe al backoffice del restaurante al stream SSE de actualizaciones de tracking.
     */
    SseEmitter subscribeToTenantStream(UUID tenantId, String ticket);

    /**
     * Emite un ticket SSE temporal de un solo uso para suscribirse al stream de un pedido del cliente.
     */
    TrackingStreamTicketResponse issueOrderStreamTicket(String slug, UUID orderId);

    /**
     * Suscribe al cliente propietario del pedido al stream SSE de actualizaciones de tracking.
     */
    SseEmitter subscribeToOrderStream(String slug, UUID orderId, String ticket);
}

