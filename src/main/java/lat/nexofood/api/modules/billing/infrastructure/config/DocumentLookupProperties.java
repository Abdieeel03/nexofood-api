package lat.nexofood.api.modules.billing.infrastructure.config;

import lat.nexofood.api.modules.billing.domain.LookupProviderType;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "nexofood.lookup")
public class DocumentLookupProperties {

    private boolean enabled = true;
    private LookupProviderType provider = LookupProviderType.DECOLECTA;
    private String token = "";
    private String decolectaBaseUrl = "https://api.decolecta.com";
    private String apisperuBaseUrl = "https://dniruc.apisperu.com";
    private int timeoutMs = 5000;
    private int rucCacheDays = 7;
    private int dniCacheDays = 30;
}
