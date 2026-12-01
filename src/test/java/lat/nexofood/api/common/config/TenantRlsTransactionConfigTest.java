package lat.nexofood.api.common.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import static org.assertj.core.api.Assertions.assertThat;

class TenantRlsTransactionConfigTest {

    @Test
    @DisplayName("El interceptor de transacciones debe envolver al advisor RLS para que set_config corra dentro de la transacción")
    void transactionAdvisorMustWrapRlsAdvisor() {
        EnableTransactionManagement enable = TenantRlsTransactionConfig.class
                .getAnnotation(EnableTransactionManagement.class);

        assertThat(enable).isNotNull();
        // Menor valor de orden = más externo
        assertThat(enable.order()).isLessThan(TenantRlsTransactionConfig.RLS_ADVISOR_ORDER);
        assertThat(TenantRlsTransactionConfig.TRANSACTION_ADVISOR_ORDER)
                .isLessThan(TenantRlsTransactionConfig.RLS_ADVISOR_ORDER);
    }
}
