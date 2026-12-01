package lat.nexofood.api.modules.billing.web.dto;

import lombok.Builder;

@Builder
public record RucLookupResponse(
        String ruc,
        String businessName,
        String fiscalAddress,
        String status,
        String condition,
        boolean activeAndHabido,
        boolean unavailable,
        boolean fromCache,
        String message
) {}
