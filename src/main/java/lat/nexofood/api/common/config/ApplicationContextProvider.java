package lat.nexofood.api.common.config;

import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;
import org.springframework.stereotype.Component;

/**
 * Proveedor estático del ApplicationContext de Spring.
 * Necesario para inyectar beans en JPA AttributeConverters,
 * que no soportan inyección estándar con @Autowired.
 */
@Component
public class ApplicationContextProvider implements ApplicationContextAware {

    private static ApplicationContext context;

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        context = applicationContext;
    }

    public static <T> T getBean(Class<T> beanClass) {
        return context.getBean(beanClass);
    }

    public static <T> T getBeanIfAvailable(Class<T> beanClass) {
        ApplicationContext ctx = context;
        if (ctx == null) {
            return null;
        }
        try {
            return ctx.getBeanProvider(beanClass).getIfAvailable();
        } catch (Exception ignored) {
            return null;
        }
    }
}
