package lat.nexofood.api.modules.billing.infrastructure.client;

import java.util.Optional;

public interface DocumentLookupClient {

    record RucLookupData(
            String ruc,
            String businessName,
            String fiscalAddress,
            String status,
            String condition
    ) {}

    record DniLookupData(
            String dni,
            String fullName
    ) {}

    Optional<RucLookupData> fetchRuc(String ruc);

    Optional<DniLookupData> fetchDni(String dni);
}
