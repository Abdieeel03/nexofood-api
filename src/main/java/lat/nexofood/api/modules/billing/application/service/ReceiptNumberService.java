package lat.nexofood.api.modules.billing.application.service;

import lat.nexofood.api.modules.billing.domain.TenantReceiptCounter;
import lat.nexofood.api.modules.billing.domain.TenantReceiptCounterId;
import lat.nexofood.api.modules.billing.infrastructure.repository.TenantReceiptCounterRepository;
import lat.nexofood.api.modules.order.domain.BillingType;
import lat.nexofood.api.modules.order.domain.Order;
import lat.nexofood.api.modules.store.domain.Tenant;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class ReceiptNumberService {

    private final TenantReceiptCounterRepository counterRepository;

    /**
     * Asigna la serie (B001 / F001), el correlativo secuencial bajo bloqueo pesimista
     * y congela el snapshot fiscal del comercio emisor en la orden.
     */
    @Transactional
    public void assignReceiptToOrder(Order order, Tenant tenant) {
        if (order == null || tenant == null || order.getBillingType() == null) {
            return;
        }
        if (tenant.getRuc() == null || tenant.getRuc().isBlank()) {
            return;
        }

        BillingType billingType = order.getBillingType();
        String series = billingType == BillingType.FACTURA ? "F001" : "B001";
        TenantReceiptCounterId counterId = new TenantReceiptCounterId(tenant.getId(), billingType);

        TenantReceiptCounter counter = counterRepository.findByIdForUpdate(counterId)
                .orElseGet(() -> initializeCounter(counterId, series));

        int nextCorrelative = (counter.getLastCorrelative() != null ? counter.getLastCorrelative() : 0) + 1;
        counter.setLastCorrelative(nextCorrelative);
        counterRepository.save(counter);

        String formattedNumber = String.format("%s-%08d", counter.getSeries(), nextCorrelative);

        order.setReceiptSeries(counter.getSeries());
        order.setReceiptCorrelative(nextCorrelative);
        order.setReceiptNumber(formattedNumber);
        order.setReceiptIssuedAt(OffsetDateTime.now());
        order.setIssuerRuc(tenant.getRuc().trim());
        order.setIssuerBusinessName(
                tenant.getBusinessName() != null && !tenant.getBusinessName().isBlank()
                        ? tenant.getBusinessName().trim()
                        : tenant.getName()
        );
        order.setIssuerFiscalAddress(
                tenant.getFiscalAddress() != null && !tenant.getFiscalAddress().isBlank()
                        ? tenant.getFiscalAddress().trim()
                        : tenant.getAddress()
        );
    }

    private TenantReceiptCounter initializeCounter(TenantReceiptCounterId counterId, String series) {
        try {
            TenantReceiptCounter created = TenantReceiptCounter.builder()
                    .id(counterId)
                    .series(series)
                    .lastCorrelative(0)
                    .build();
            return counterRepository.saveAndFlush(created);
        } catch (DataIntegrityViolationException ex) {
            return counterRepository.findByIdForUpdate(counterId)
                    .orElseThrow(() -> ex);
        }
    }
}
