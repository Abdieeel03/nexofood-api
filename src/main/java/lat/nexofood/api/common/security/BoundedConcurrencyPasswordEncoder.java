package lat.nexofood.api.common.security;

import lat.nexofood.api.common.exception.TooManyRequestsException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Envoltorio (Bulkhead) sobre {@link PasswordEncoder} que limita el número máximo
 * de operaciones BCrypt concurrentes mediante un {@link Semaphore} justo (FIFO).
 * <p>
 * Con Virtual Threads habilitados, una avalancha de inicios de sesión o un ataque
 * de fuerza bruta distribuido podría lanzar cientos de hashes BCrypt simultáneos,
 * saturando el 100% de la CPU y degradando WebSockets, SSE y pedidos activos.
 * Este limitador encola picos legítimos sin bloquear hilos del sistema operativo
 * y rechaza rápidamente (HTTP 429) excesos extremos si la espera supera el umbral.
 */
public class BoundedConcurrencyPasswordEncoder implements PasswordEncoder {

    private static final String OVERLOAD_MESSAGE =
            "El servidor está procesando demasiadas solicitudes de autenticación simultáneas. Intenta nuevamente en unos segundos.";

    private final PasswordEncoder delegate;
    private final Semaphore semaphore;
    private final long acquireTimeoutMs;

    public BoundedConcurrencyPasswordEncoder(int maxConcurrency, long acquireTimeoutMs) {
        this(new BCryptPasswordEncoder(), maxConcurrency, acquireTimeoutMs);
    }

    public BoundedConcurrencyPasswordEncoder(PasswordEncoder delegate, int maxConcurrency, long acquireTimeoutMs) {
        this.delegate = delegate;
        this.semaphore = new Semaphore(Math.max(1, maxConcurrency), true);
        this.acquireTimeoutMs = Math.max(100L, acquireTimeoutMs);
    }

    @Override
    public String encode(CharSequence rawPassword) {
        acquirePermit();
        try {
            return delegate.encode(rawPassword);
        } finally {
            semaphore.release();
        }
    }

    @Override
    public boolean matches(CharSequence rawPassword, String encodedPassword) {
        acquirePermit();
        try {
            return delegate.matches(rawPassword, encodedPassword);
        } finally {
            semaphore.release();
        }
    }

    @Override
    public boolean upgradeEncoding(String encodedPassword) {
        return delegate.upgradeEncoding(encodedPassword);
    }

    private void acquirePermit() {
        boolean acquired;
        try {
            acquired = semaphore.tryAcquire(acquireTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TooManyRequestsException(OVERLOAD_MESSAGE, 3L);
        }
        if (!acquired) {
            throw new TooManyRequestsException(OVERLOAD_MESSAGE, 3L);
        }
    }
}
