package lat.nexofood.api.modules.store.application.service.tenant;

import lat.nexofood.api.common.exception.BadRequestException;
import lat.nexofood.api.modules.billing.application.service.DocumentLookupService;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;
import lat.nexofood.api.modules.store.domain.Tenant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

@Service
public class TenantFiscalService {

    private final DocumentLookupService documentLookupService;

    @Autowired
    public TenantFiscalService(@Autowired(required = false) DocumentLookupService documentLookupService) {
        this.documentLookupService = documentLookupService;
    }

    public void applyFiscalData(
            Tenant tenant,
            String rawRuc,
            String fallbackBusinessName,
            String fallbackFiscalAddress,
            Boolean allowInvoice
    ) {
        if (allowInvoice != null) {
            tenant.setAllowInvoice(allowInvoice);
        }

        if (rawRuc == null) {
            return;
        }

        String trimmedRuc = rawRuc.trim();
        if (trimmedRuc.isEmpty()) {
            // Regreso a Nivel 0 (sin RUC)
            tenant.setRuc(null);
            tenant.setBusinessName(null);
            tenant.setFiscalAddress(null);
            tenant.setRucStatus(null);
            tenant.setRucCondition(null);
            return;
        }

        if (!trimmedRuc.matches("^(10|20)\\d{9}$")) {
            throw new BadRequestException("El RUC del restaurante debe tener 11 dígitos y empezar con 10 o 20.");
        }

        if (documentLookupService == null) {
            tenant.setRuc(trimmedRuc);
            tenant.setBusinessName(trimOrNull(fallbackBusinessName));
            tenant.setFiscalAddress(trimOrNull(fallbackFiscalAddress));
            return;
        }

        if (!documentLookupService.isValidPeruRuc(trimmedRuc)) {
            throw new BadRequestException("El RUC del restaurante no tiene un dígito verificador SUNAT válido.");
        }

        RucLookupResponse lookup = documentLookupService.lookupRuc(trimmedRuc);
        if (lookup.unavailable()) {
            // Fallback cuando Decolecta/APIsPERU no responde
            tenant.setRuc(trimmedRuc);
            tenant.setBusinessName(trimOrNull(fallbackBusinessName));
            tenant.setFiscalAddress(trimOrNull(fallbackFiscalAddress));
            tenant.setRucStatus(null);
            tenant.setRucCondition(null);
            return;
        }

        if (!lookup.activeAndHabido()) {
            throw new BadRequestException(
                    "El RUC " + trimmedRuc + " debe encontrarse ACTIVO y HABIDO en SUNAT (actual: "
                            + lookup.status() + " / " + lookup.condition() + ").");
        }

        tenant.setRuc(trimmedRuc);
        tenant.setBusinessName(lookup.businessName());
        tenant.setFiscalAddress(lookup.fiscalAddress() != null
                ? lookup.fiscalAddress()
                : trimOrNull(fallbackFiscalAddress));
        tenant.setRucStatus(lookup.status());
        tenant.setRucCondition(lookup.condition());
    }

    private String trimOrNull(String value) {
        return value != null && !value.isBlank() ? value.trim() : null;
    }
}
