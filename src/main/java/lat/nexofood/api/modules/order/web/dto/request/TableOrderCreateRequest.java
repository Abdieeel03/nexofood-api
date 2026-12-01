package lat.nexofood.api.modules.order.web.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lat.nexofood.api.modules.order.domain.BillingType;
import lombok.Builder;

import java.util.List;

@Builder
public record TableOrderCreateRequest(
        @NotBlank(message = "El número o identificador de mesa es obligatorio")
        @Size(max = 30, message = "El identificador de mesa no puede superar los 30 caracteres")
        String tableNumber,

        @Size(max = 50, message = "El método de pago no puede superar los 50 caracteres")
        String paymentMethod,

        BillingType billingType,

        @Size(max = 20, message = "El DNI no puede superar los 20 caracteres")
        String dni,

        @Size(max = 255, message = "El nombre para boleta no puede superar los 255 caracteres")
        String customerBillingName,

        @Size(max = 20, message = "El RUC no puede superar los 20 caracteres")
        String ruc,

        @Size(max = 255, message = "La razón social no puede superar los 255 caracteres")
        String businessName,

        @Size(max = 255, message = "La dirección fiscal no puede superar los 255 caracteres")
        String fiscalAddress,

        @Size(max = 1000, message = "Las notas del pedido no pueden superar los 1000 caracteres")
        String notes,

        @NotEmpty(message = "El pedido debe contener al menos un producto")
        @Valid
        List<OrderItemRequest> items
) {}
