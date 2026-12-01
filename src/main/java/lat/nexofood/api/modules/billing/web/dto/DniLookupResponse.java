package lat.nexofood.api.modules.billing.web.dto;

import lombok.Builder;

@Builder
public record DniLookupResponse(
        String dni,
        String fullName,
        boolean unavailable,
        boolean fromCache,
        String message
) {}
