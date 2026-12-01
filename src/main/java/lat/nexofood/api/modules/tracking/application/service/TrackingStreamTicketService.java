package lat.nexofood.api.modules.tracking.application.service;

import lat.nexofood.api.modules.tracking.web.dto.response.TrackingStreamTicketResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
public class TrackingStreamTicketService {

    private static final int TICKET_BYTE_LENGTH = 32;

    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, TicketEntry> tickets = new ConcurrentHashMap<>();

    @Value("${app.tracking.sse.ticket-ttl-seconds:30}")
    private long ticketTtlSeconds = 30L;

    public TrackingStreamTicketResponse issueTenantTicket(UUID tenantId, UUID userId) {
        if (tenantId == null || userId == null) {
            throw new IllegalArgumentException("tenantId y userId son obligatorios para emitir un ticket SSE");
        }
        return issueTicket(TicketScope.TENANT, tenantId, null, userId);
    }

    public TrackingStreamTicketResponse issueOrderTicket(UUID tenantId, UUID orderId, UUID userId) {
        if (tenantId == null || orderId == null || userId == null) {
            throw new IllegalArgumentException("tenantId, orderId y userId son obligatorios para emitir un ticket SSE");
        }
        return issueTicket(TicketScope.ORDER, tenantId, orderId, userId);
    }

    public Optional<UUID> consumeTenantTicket(String ticket, UUID expectedTenantId) {
        if (expectedTenantId == null) {
            return Optional.empty();
        }
        return consumeTicket(ticket, TicketScope.TENANT, expectedTenantId, null)
                .map(TicketEntry::userId);
    }

    public Optional<UUID> consumeOrderTicket(String ticket, UUID expectedTenantId, UUID expectedOrderId) {
        if (expectedTenantId == null || expectedOrderId == null) {
            return Optional.empty();
        }
        return consumeTicket(ticket, TicketScope.ORDER, expectedTenantId, expectedOrderId)
                .map(TicketEntry::userId);
    }

    @Scheduled(fixedDelayString = "${app.tracking.sse.ticket-cleanup-interval-ms:60000}")
    public void purgeExpiredTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(entry -> !entry.getValue().expiresAt().isAfter(now));
    }

    public long getTicketTtlSeconds() {
        return ticketTtlSeconds;
    }

    public void setTicketTtlSeconds(long ticketTtlSeconds) {
        this.ticketTtlSeconds = ticketTtlSeconds;
    }

    int getActiveTicketCount() {
        return tickets.size();
    }

    private TrackingStreamTicketResponse issueTicket(TicketScope scope, UUID tenantId, UUID orderId, UUID userId) {
        long effectiveTtl = Math.max(5L, ticketTtlSeconds);
        Instant expiresAt = Instant.now().plusSeconds(effectiveTtl);
        String token = generateToken();

        tickets.put(token, new TicketEntry(scope, tenantId, orderId, userId, expiresAt));

        return TrackingStreamTicketResponse.builder()
                .ticket(token)
                .expiresInSeconds(effectiveTtl)
                .expiresAt(OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .build();
    }

    private Optional<TicketEntry> consumeTicket(
            String ticket,
            TicketScope expectedScope,
            UUID expectedTenantId,
            UUID expectedOrderId
    ) {
        if (ticket == null || ticket.isBlank()) {
            return Optional.empty();
        }

        TicketEntry entry = tickets.remove(ticket.trim());
        if (entry == null) {
            return Optional.empty();
        }

        if (!entry.expiresAt().isAfter(Instant.now())) {
            log.debug("Ticket SSE de tracking expirado descartado para usuario {}", entry.userId());
            return Optional.empty();
        }

        if (entry.scope() != expectedScope || !expectedTenantId.equals(entry.tenantId())) {
            return Optional.empty();
        }

        if (expectedScope == TicketScope.ORDER && !expectedOrderId.equals(entry.orderId())) {
            return Optional.empty();
        }

        return Optional.of(entry);
    }

    private String generateToken() {
        byte[] bytes = new byte[TICKET_BYTE_LENGTH];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private enum TicketScope {
        TENANT,
        ORDER
    }

    private record TicketEntry(
            TicketScope scope,
            UUID tenantId,
            UUID orderId,
            UUID userId,
            Instant expiresAt
    ) {
    }
}
