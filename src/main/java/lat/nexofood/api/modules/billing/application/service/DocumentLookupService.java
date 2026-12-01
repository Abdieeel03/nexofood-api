package lat.nexofood.api.modules.billing.application.service;

import lat.nexofood.api.modules.billing.web.dto.DniLookupResponse;
import lat.nexofood.api.modules.billing.web.dto.RucLookupResponse;

public interface DocumentLookupService {

    RucLookupResponse lookupRuc(String ruc);

    DniLookupResponse lookupDni(String dni);

    boolean isValidPeruRuc(String ruc);
}
