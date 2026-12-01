package lat.nexofood.api.common.config;

import org.aopalliance.intercept.MethodInterceptor;
import org.springframework.aop.Advisor;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.ComposablePointcut;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.core.Ordered;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;

/**
 * Configura un interceptor AOP transaccional que invoca {@link TenantTransactionSynchronization}
 * al inicio de cada método o clase anotada con {@link Transactional}.
 * <p>
 * El interceptor de transacciones se registra con un orden menor (más externo) que este advisor,
 * de modo que {@code set_config('app.current_tenant_id', ...)} se ejecute SIEMPRE dentro de la
 * transacción de negocio y antes de la primera consulta. Con ambos en {@code LOWEST_PRECEDENCE}
 * el advisor RLS quedaba fuera de la transacción: su {@code set_config} se perdía y las tablas con
 * {@code FORCE ROW LEVEL SECURITY} (p. ej. {@code product_stock}) no devolvían filas ni aceptaban inserts.
 */
@Configuration
@EnableTransactionManagement(proxyTargetClass = true, order = TenantRlsTransactionConfig.TRANSACTION_ADVISOR_ORDER)
@Role(BeanDefinition.ROLE_INFRASTRUCTURE)
public class TenantRlsTransactionConfig {

    /** Debe ser menor que {@link #RLS_ADVISOR_ORDER} para que la transacción envuelva al advisor RLS. */
    public static final int TRANSACTION_ADVISOR_ORDER = Ordered.LOWEST_PRECEDENCE - 100;
    public static final int RLS_ADVISOR_ORDER = Ordered.LOWEST_PRECEDENCE;

    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    public Advisor tenantRlsTransactionAdvisor(
            ObjectProvider<TenantTransactionSynchronization> synchronizationProvider
    ) {
        Pointcut classPointcut = new AnnotationMatchingPointcut(Transactional.class, true);
        Pointcut methodPointcut = new AnnotationMatchingPointcut(null, Transactional.class, true);
        ComposablePointcut pointcut = new ComposablePointcut(classPointcut).union(methodPointcut);

        MethodInterceptor interceptor = invocation -> {
            Class<?> targetClass = invocation.getThis() != null ? invocation.getThis().getClass() : null;
            if (targetClass != null && !TenantConnectionPreparer.class.isAssignableFrom(targetClass)) {
                TenantTransactionSynchronization sync = synchronizationProvider.getIfAvailable();
                if (sync != null) {
                    sync.prepareCurrentTransactionIfNeeded();
                }
            }
            return invocation.proceed();
        };

        DefaultPointcutAdvisor advisor = new DefaultPointcutAdvisor(pointcut, interceptor);
        advisor.setOrder(RLS_ADVISOR_ORDER);
        return advisor;
    }
}
