package lat.nexofood.api.modules.inventory.web.dto.request;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Builder;

import java.math.BigDecimal;
import java.util.UUID;

@Builder
public record ProductStockEntryRequest(
        @NotNull(message = "El ID del producto es obligatorio")
        UUID productId,

        @NotNull(message = "La cantidad a ingresar es obligatoria")
        @Min(value = 1, message = "La cantidad a ingresar debe ser mayor a 0")
        Integer quantity,

        @NotNull(message = "El costo unitario es obligatorio")
        @DecimalMin(value = "0.00", message = "El costo unitario no puede ser negativo")
        @DecimalMax(value = "99999999.99", message = "El costo unitario excede el límite permitido")
        BigDecimal unitCost,

        @Size(max = 255, message = "Las notas no pueden exceder los 255 caracteres")
        String notes
) {}
