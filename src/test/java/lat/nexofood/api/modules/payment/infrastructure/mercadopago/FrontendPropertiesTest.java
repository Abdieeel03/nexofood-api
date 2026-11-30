package lat.nexofood.api.modules.payment.infrastructure.mercadopago;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FrontendPropertiesTest {

    @Test
    @DisplayName("Sin storeBaseUrlPattern usa el comportamiento por defecto con normalizeBaseUrl y orderResultPath")
    void buildOrderResultUrlWithoutStoreBaseUrlPattern() {
        FrontendProperties props = new FrontendProperties();
        props.setBaseUrl("http://localhost:5173");

        String url = props.buildOrderResultUrl("la-pizzeria", "pay-123", "approved");

        assertEquals("http://localhost:5173/store/la-pizzeria/checkout/result?paymentId=pay-123&status=approved", url);
    }

    @Test
    @DisplayName("Con storeBaseUrlPattern en blanco o nulo mantiene el comportamiento por defecto")
    void buildOrderResultUrlWithBlankStoreBaseUrlPattern() {
        FrontendProperties props = new FrontendProperties();
        props.setBaseUrl("https://nexofood-app.com/");
        props.setStoreBaseUrlPattern("   ");

        String url = props.buildOrderResultUrl("la-pizzeria", "pay-456", "pending");

        assertEquals("https://nexofood-app.com/store/la-pizzeria/checkout/result?paymentId=pay-456&status=pending", url);
    }

    @Test
    @DisplayName("Con storeBaseUrlPattern y orderResultPath por defecto elimina prefijo /store/{slug} y genera URL de subdominio")
    void buildOrderResultUrlWithStoreBaseUrlPatternDefaultOrderResultPath() {
        FrontendProperties props = new FrontendProperties();
        props.setStoreBaseUrlPattern("https://{slug}.nexofood-app.com");

        String url = props.buildOrderResultUrl("la-pizzeria", "pay-789", "approved");

        assertEquals("https://la-pizzeria.nexofood-app.com/checkout/result?paymentId=pay-789&status=approved", url);
    }

    @Test
    @DisplayName("Con storeBaseUrlPattern con barra final y orderResultPath personalizado sin prefijo /store/")
    void buildOrderResultUrlWithTrailingSlashInPatternAndCustomPath() {
        FrontendProperties props = new FrontendProperties();
        props.setStoreBaseUrlPattern("https://{slug}.nexofood-app.com/");
        props.setOrderResultPath("/checkout/result");

        String url = props.buildOrderResultUrl("burgers", "pay-999", "failure");

        assertEquals("https://burgers.nexofood-app.com/checkout/result?paymentId=pay-999&status=failure", url);
    }

    @Test
    @DisplayName("Con storeBaseUrlPattern para localhost con puerto")
    void buildOrderResultUrlForLocalhostSubdomain() {
        FrontendProperties props = new FrontendProperties();
        props.setStoreBaseUrlPattern("http://{slug}.localhost:3000");

        String url = props.buildOrderResultUrl("tacos-el-pastor", "pay-111", "approved");

        assertEquals("http://tacos-el-pastor.localhost:3000/checkout/result?paymentId=pay-111&status=approved", url);
    }

    @Test
    @DisplayName("Maneja slug nulo sin lanzar excepción")
    void buildOrderResultUrlWithNullSlug() {
        FrontendProperties props = new FrontendProperties();
        props.setStoreBaseUrlPattern("https://{slug}.nexofood-app.com");

        String url = props.buildOrderResultUrl(null, "pay-000", "approved");

        assertEquals("https://.nexofood-app.com/checkout/result?paymentId=pay-000&status=approved", url);
    }
}
