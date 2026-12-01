package lat.nexofood.api.security.ratelimit;

import jakarta.servlet.FilterChain;
import lat.nexofood.api.common.exception.TooManyRequestsException;
import lat.nexofood.api.common.security.BoundedConcurrencyPasswordEncoder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AuthRateLimitFilterTest {

    @Test
    @DisplayName("Debe permitir peticiones dentro del límite y retornar 429 Too Many Requests al exceder la cuota")
    void shouldBlockRequestsWhenRateLimitExceeded() throws Exception {
        AuthRateLimitService rateLimitService = new AuthRateLimitService(3, 60);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimitService, true);
        FilterChain filterChain = mock(FilterChain.class);

        for (int i = 0; i < 3; i++) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            request.setRemoteAddr("192.168.1.50");
            MockHttpServletResponse response = new MockHttpServletResponse();

            filter.doFilter(request, response, filterChain);

            assertThat(response.getStatus()).isEqualTo(HttpStatus.OK.value());
            assertThat(response.getHeader("X-Rate-Limit-Remaining")).isNotNull();
        }

        // 4to intento desde la misma IP debe ser bloqueado con 429
        MockHttpServletRequest blockedRequest = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        blockedRequest.setRemoteAddr("192.168.1.50");
        MockHttpServletResponse blockedResponse = new MockHttpServletResponse();

        filter.doFilter(blockedRequest, blockedResponse, filterChain);

        assertThat(blockedResponse.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
        assertThat(blockedResponse.getHeader("Retry-After")).isNotNull();
        assertThat(blockedResponse.getContentAsString()).contains("Demasiadas solicitudes de autenticación");
        verify(filterChain, times(3)).doFilter(any(), any());
    }

    @Test
    @DisplayName("Debe aplicar rate limiting también a rutas contextuales /api/v1/store/{slug}/auth/*")
    void shouldApplyRateLimitToStoreAuthEndpoints() throws Exception {
        AuthRateLimitService rateLimitService = new AuthRateLimitService(1, 60);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimitService, true);
        FilterChain filterChain = mock(FilterChain.class);

        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/v1/store/burger-bros/auth/login");
        req1.setRemoteAddr("10.0.0.15");
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        filter.doFilter(req1, res1, filterChain);
        assertThat(res1.getStatus()).isEqualTo(HttpStatus.OK.value());

        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/v1/store/burger-bros/auth/register");
        req2.setRemoteAddr("10.0.0.15");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        filter.doFilter(req2, res2, filterChain);
        assertThat(res2.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    @DisplayName("Debe priorizar el header CF-Connecting-IP sobre remoteAddr para usuarios detrás de Cloudflare")
    void shouldPrioritizeCloudflareConnectingIpHeader() throws Exception {
        AuthRateLimitService rateLimitService = new AuthRateLimitService(1, 60);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimitService, true);
        FilterChain filterChain = mock(FilterChain.class);

        // Cliente 1 detrás del proxy Cloudflare (remoteAddr 127.0.0.1, pero CF-Connecting-IP distinta)
        MockHttpServletRequest req1 = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        req1.setRemoteAddr("127.0.0.1");
        req1.addHeader("CF-Connecting-IP", "200.48.12.34");
        MockHttpServletResponse res1 = new MockHttpServletResponse();
        filter.doFilter(req1, res1, filterChain);
        assertThat(res1.getStatus()).isEqualTo(HttpStatus.OK.value());

        // Cliente 2 también llega desde el mismo túnel (remoteAddr 127.0.0.1) pero IP pública distinta
        MockHttpServletRequest req2 = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        req2.setRemoteAddr("127.0.0.1");
        req2.addHeader("CF-Connecting-IP", "181.65.40.90");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        filter.doFilter(req2, res2, filterChain);
        // Debe ser permitida porque no comparte el bucket con la IP 200.48.12.34
        assertThat(res2.getStatus()).isEqualTo(HttpStatus.OK.value());
    }

    @Test
    @DisplayName("Debe aplicar refresh-capacity diferenciado a /api/v1/auth/refresh permitiendo mayor cuota que login")
    void shouldAllowHigherCapacityForRefreshEndpoint() throws Exception {
        // Capacidad 2 para login, 5 para refresh
        AuthRateLimitService rateLimitService = new AuthRateLimitService(2, 5, 60);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimitService, true);
        FilterChain filterChain = mock(FilterChain.class);

        // Agotar las 2 solicitudes de login desde la IP 10.0.0.99
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest loginReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            loginReq.setRemoteAddr("10.0.0.99");
            MockHttpServletResponse loginRes = new MockHttpServletResponse();
            filter.doFilter(loginReq, loginRes, filterChain);
            assertThat(loginRes.getStatus()).isEqualTo(HttpStatus.OK.value());
        }

        // La 3ra de login es bloqueada con 429
        MockHttpServletRequest loginBlockedReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        loginBlockedReq.setRemoteAddr("10.0.0.99");
        MockHttpServletResponse loginBlockedRes = new MockHttpServletResponse();
        filter.doFilter(loginBlockedReq, loginBlockedRes, filterChain);
        assertThat(loginBlockedRes.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());

        // Sin embargo, las solicitudes a /api/v1/auth/refresh desde esa misma IP deben permitirse hasta 5 veces
        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest refreshReq = new MockHttpServletRequest("POST", "/api/v1/auth/refresh");
            refreshReq.setRemoteAddr("10.0.0.99");
            MockHttpServletResponse refreshRes = new MockHttpServletResponse();
            filter.doFilter(refreshReq, refreshRes, filterChain);
            assertThat(refreshRes.getStatus()).isEqualTo(HttpStatus.OK.value());
        }

        // La 6ta de refresh es bloqueada con 429
        MockHttpServletRequest refreshBlockedReq = new MockHttpServletRequest("POST", "/api/v1/auth/refresh");
        refreshBlockedReq.setRemoteAddr("10.0.0.99");
        MockHttpServletResponse refreshBlockedRes = new MockHttpServletResponse();
        filter.doFilter(refreshBlockedReq, refreshBlockedRes, filterChain);
        assertThat(refreshBlockedRes.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
    }

    @Test
    @DisplayName("Debe aislar usuarios distintos tras el BFF de Vercel cuando X-Bff-Signature es válida y rechazar firmas falsas")
    void shouldUseSignedBffClientIpAndRejectForgedSignatures() throws Exception {
        String secret = "super-secret-bff-hmac-key";
        AuthRateLimitService rateLimitService = new AuthRateLimitService(1, 60);
        AuthRateLimitFilter filter = new AuthRateLimitFilter(rateLimitService, true, secret);
        FilterChain filterChain = mock(FilterChain.class);

        String ts = String.valueOf(Instant.now().getEpochSecond());

        // Usuario 1 llega desde la IP compartida de Vercel (44.210.82.143) pero con firma HMAC válida para 38.25.53.79
        MockHttpServletRequest reqUser1 = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        reqUser1.addHeader("CF-Connecting-IP", "44.210.82.143");
        reqUser1.addHeader(AuthRateLimitFilter.HEADER_BFF_CLIENT_IP, "38.25.53.79");
        reqUser1.addHeader(AuthRateLimitFilter.HEADER_BFF_TIMESTAMP, ts);
        reqUser1.addHeader(AuthRateLimitFilter.HEADER_BFF_SIGNATURE, sign(secret, ts, "38.25.53.79"));
        MockHttpServletResponse resUser1 = new MockHttpServletResponse();
        filter.doFilter(reqUser1, resUser1, filterChain);
        assertThat(resUser1.getStatus()).isEqualTo(HttpStatus.OK.value());

        // Usuario 2 llega desde la MISMA IP de Vercel (44.210.82.143) con su propia IP real firmada (190.235.10.22)
        MockHttpServletRequest reqUser2 = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        reqUser2.addHeader("CF-Connecting-IP", "44.210.82.143");
        reqUser2.addHeader(AuthRateLimitFilter.HEADER_BFF_CLIENT_IP, "190.235.10.22");
        reqUser2.addHeader(AuthRateLimitFilter.HEADER_BFF_TIMESTAMP, ts);
        reqUser2.addHeader(AuthRateLimitFilter.HEADER_BFF_SIGNATURE, sign(secret, ts, "190.235.10.22"));
        MockHttpServletResponse resUser2 = new MockHttpServletResponse();
        filter.doFilter(reqUser2, resUser2, filterChain);
        assertThat(resUser2.getStatus()).isEqualTo(HttpStatus.OK.value());

        // Atacante intenta falsificar X-Bff-Client-Ip directo contra Cloudflare sin conocer el secreto
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest spoofReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            spoofReq.addHeader("CF-Connecting-IP", "203.0.113.55");
            spoofReq.addHeader(AuthRateLimitFilter.HEADER_BFF_CLIENT_IP, "198.51.100." + i);
            spoofReq.addHeader(AuthRateLimitFilter.HEADER_BFF_TIMESTAMP, ts);
            spoofReq.addHeader(AuthRateLimitFilter.HEADER_BFF_SIGNATURE, "deadbeef");
            MockHttpServletResponse spoofRes = new MockHttpServletResponse();
            filter.doFilter(spoofReq, spoofRes, filterChain);
            if (i == 0) {
                assertThat(spoofRes.getStatus()).isEqualTo(HttpStatus.OK.value());
            } else {
                // La segunda petición cae en el bucket de CF-Connecting-IP (203.0.113.55) y es bloqueada
                assertThat(spoofRes.getStatus()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS.value());
            }
        }
    }

    @Test
    @DisplayName("BoundedConcurrencyPasswordEncoder debe limitar hashes simultáneos y lanzar TooManyRequestsException al saturarse")
    void boundedConcurrencyPasswordEncoderShouldRejectExcessFlood() throws Exception {
        CountDownLatch insideEncode = new CountDownLatch(1);
        CountDownLatch releaseEncode = new CountDownLatch(1);

        PasswordEncoder slowDelegate = new PasswordEncoder() {
            @Override
            public String encode(CharSequence rawPassword) {
                insideEncode.countDown();
                try {
                    releaseEncode.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return "hashed";
            }

            @Override
            public boolean matches(CharSequence rawPassword, String encodedPassword) {
                return true;
            }
        };

        BoundedConcurrencyPasswordEncoder encoder = new BoundedConcurrencyPasswordEncoder(slowDelegate, 1, 100L);
        var executor = Executors.newVirtualThreadPerTaskExecutor();
        try {
            Future<String> first = executor.submit(() -> encoder.encode("pass1"));
            assertThat(insideEncode.await(2, TimeUnit.SECONDS)).isTrue();

            assertThatThrownBy(() -> encoder.encode("pass2"))
                    .isInstanceOf(TooManyRequestsException.class);

            releaseEncode.countDown();
            assertThat(first.get(2, TimeUnit.SECONDS)).isEqualTo("hashed");
        } finally {
            executor.shutdownNow();
        }
    }

    private static String sign(String secret, String ts, String ip) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] raw = mac.doFinal((ts + ":" + ip).getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(raw);
    }
}
