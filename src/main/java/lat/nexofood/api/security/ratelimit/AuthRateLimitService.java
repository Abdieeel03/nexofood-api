package lat.nexofood.api.security.ratelimit;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Servicio de limitación de tasa (Rate Limiting) basado en Bucket4j (algoritmo Token Bucket)
 * con almacenamiento acotado en Caffeine para proteger contra ataques de fuerza bruta,
 * enumeración e inundación de memoria (OOM) por rotación masiva de IPs.
 */
@Service
public class AuthRateLimitService {

    private static final long MAX_TRACKED_BUCKETS = 50_000L;
    private static final long BUCKET_IDLE_EXPIRATION_MINUTES = 15L;

    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(MAX_TRACKED_BUCKETS)
            .expireAfterAccess(BUCKET_IDLE_EXPIRATION_MINUTES, TimeUnit.MINUTES)
            .build();

    @Value("${app.security.rate-limit.capacity:20}")
    private int capacity = 20;

    @Value("${app.security.rate-limit.refresh-capacity:240}")
    private int refreshCapacity = 240;

    @Value("${app.security.rate-limit.refill-seconds:60}")
    private long refillSeconds = 60L;

    public AuthRateLimitService() {
    }

    public AuthRateLimitService(int capacity, long refillSeconds) {
        this.capacity = capacity;
        this.refreshCapacity = capacity;
        this.refillSeconds = refillSeconds;
    }

    public AuthRateLimitService(int capacity, int refreshCapacity, long refillSeconds) {
        this.capacity = capacity;
        this.refreshCapacity = refreshCapacity;
        this.refillSeconds = refillSeconds;
    }

    public Bucket resolveBucket(String key) {
        return buckets.get(key, this::newBucket);
    }

    public ConsumptionProbe tryConsume(String key) {
        return resolveBucket(key).tryConsumeAndReturnRemaining(1);
    }

    public void clearAll() {
        buckets.invalidateAll();
    }

    public int getCapacity() {
        return capacity;
    }

    public int getRefreshCapacity() {
        return refreshCapacity;
    }

    public long getRefillSeconds() {
        return refillSeconds;
    }

    private Bucket newBucket(String key) {
        int bucketCapacity = isRefreshKey(key) ? refreshCapacity : capacity;
        Bandwidth limit = Bandwidth.builder()
                .capacity(bucketCapacity)
                .refillIntervally(bucketCapacity, Duration.ofSeconds(refillSeconds))
                .build();
        return Bucket.builder()
                .addLimit(limit)
                .build();
    }

    private boolean isRefreshKey(String key) {
        return key != null && key.endsWith("/api/v1/auth/refresh");
    }
}
