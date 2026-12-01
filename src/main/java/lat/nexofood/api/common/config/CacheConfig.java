package lat.nexofood.api.common.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.TimeUnit;

/**
 * Configuración de caché en memoria de alto rendimiento basada en Caffeine.
 * Optimiza las lecturas públicas concurrentes (menús, catálogos y planes)
 * evitando sobrecargar la base de datos de Supabase en picos de tráfico.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String CACHE_STOREFRONT_MENU = "storefront_menu";
    public static final String CACHE_STOREFRONT_CATEGORIES = "storefront_categories";
    public static final String CACHE_SUBSCRIPTION_PLANS = "subscription_plans";
    public static final String CACHE_DOCUMENT_LOOKUP = "document_lookup";
    public static final String CACHE_AUTH_USER_DETAILS = "auth_user_details";
    public static final String CACHE_TENANT_ACCESS_ROLE = "tenant_access_role";
    public static final String CACHE_TENANT_ID_BY_SLUG = "tenant_id_by_slug";

    @Bean
    public CacheManager cacheManager() {
        CaffeineCacheManager cacheManager = new CaffeineCacheManager();

        // Menú público completo por slug (5 minutos de TTL, máx 500 restaurantes en RAM)
        cacheManager.registerCustomCache(
                CACHE_STOREFRONT_MENU,
                Caffeine.newBuilder()
                        .maximumSize(500)
                        .expireAfterWrite(5, TimeUnit.MINUTES)
                        .recordStats()
                        .build()
        );

        // Categorías activas del storefront (10 minutos de TTL)
        cacheManager.registerCustomCache(
                CACHE_STOREFRONT_CATEGORIES,
                Caffeine.newBuilder()
                        .maximumSize(500)
                        .expireAfterWrite(10, TimeUnit.MINUTES)
                        .recordStats()
                        .build()
        );

        // Catálogo de planes de suscripción (1 hora de TTL)
        cacheManager.registerCustomCache(
                CACHE_SUBSCRIPTION_PLANS,
                Caffeine.newBuilder()
                        .maximumSize(50)
                        .expireAfterWrite(1, TimeUnit.HOURS)
                        .recordStats()
                        .build()
        );

        // Consultas RUC / DNI en RAM (12 horas de TTL, máx 2000 documentos)
        cacheManager.registerCustomCache(
                CACHE_DOCUMENT_LOOKUP,
                Caffeine.newBuilder()
                        .maximumSize(2000)
                        .expireAfterWrite(12, TimeUnit.HOURS)
                        .recordStats()
                        .build()
        );

        // Detalles de autenticación JWT por email (60s TTL, invalidado al mutar User)
        cacheManager.registerCustomCache(
                CACHE_AUTH_USER_DETAILS,
                Caffeine.newBuilder()
                        .maximumSize(5000)
                        .expireAfterWrite(60, TimeUnit.SECONDS)
                        .recordStats()
                        .build()
        );

        // Rol efectivo de staff/owner por tenantId:userId (60s TTL, invalidado al mutar TenantMember/Tenant)
        cacheManager.registerCustomCache(
                CACHE_TENANT_ACCESS_ROLE,
                Caffeine.newBuilder()
                        .maximumSize(10000)
                        .expireAfterWrite(60, TimeUnit.SECONDS)
                        .recordStats()
                        .build()
        );

        // Resolución rápida slug -> tenantId en TenantContextFilter (5 min TTL, invalidado al mutar Tenant)
        cacheManager.registerCustomCache(
                CACHE_TENANT_ID_BY_SLUG,
                Caffeine.newBuilder()
                        .maximumSize(1000)
                        .expireAfterWrite(5, TimeUnit.MINUTES)
                        .recordStats()
                        .build()
        );

        return cacheManager;
    }
}
