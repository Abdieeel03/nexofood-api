package lat.nexofood.api.modules.realtime.application.service;

import lat.nexofood.api.common.exception.ForbiddenException;
import lat.nexofood.api.common.security.CurrentUserProvider;
import lat.nexofood.api.common.security.TenantAccessService;
import lat.nexofood.api.modules.realtime.web.dto.RealtimeTicketResponse;
import lat.nexofood.api.modules.store.domain.TenantStaffRole;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
@RequiredArgsConstructor
public class RealtimeTicketService {

    private static final int TICKET_BYTE_LENGTH = 32;
    private static final int MAX_TICKETS = 5000;

    private final CurrentUserProvider currentUserProvider;
    private final TenantAccessService tenantAccessService;
    private final SecureRandom secureRandom = new SecureRandom();
    private final ConcurrentHashMap<String, TicketEntry> tickets = new ConcurrentHashMap<>();

    @Value("${app.realtime.ws.ticket-ttl-seconds:60}")
    private long ticketTtlSeconds = 60L;

    @Transactional(readOnly = true)
    public RealtimeTicketResponse issueTicket(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("El tenantId es obligatorio para emitir un ticket WebSocket");
        }
        UUID userId = currentUserProvider.getCurrentUserId();
        TenantStaffRole staffRole = tenantAccessService.isSuperAdmin()
                ? TenantStaffRole.OWNER
                : tenantAccessService.getCurrentUserRoleInTenant(tenantId)
                        .orElseThrow(() -> new ForbiddenException("No eres miembro activo de este restaurante"));

        return issueTicketFor(userId, tenantId, staffRole);
    }

    public RealtimeTicketResponse issueTicketFor(UUID userId, UUID tenantId, TenantStaffRole staffRole) {
        if (userId == null || tenantId == null) {
            throw new IllegalArgumentException("userId y tenantId son obligatorios");
        }
        if (tickets.size() >= MAX_TICKETS) {
            purgeExpiredTickets();
        }
        long effectiveTtl = Math.max(10L, ticketTtlSeconds);
        Instant expiresAt = Instant.now().plusSeconds(effectiveTtl);
        String token = generateToken();
        tickets.put(token, new TicketEntry(userId, tenantId, staffRole, expiresAt));

        return RealtimeTicketResponse.builder()
                .ticket(token)
                .expiresInSeconds(effectiveTtl)
                .expiresAt(OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .build();
    }

    public Optional<TicketEntry> consumeTicket(String ticket, UUID expectedTenantId) {
        if (ticket == null || ticket.isBlank() || expectedTenantId == null) {
            return Optional.empty();
        }
        TicketEntry entry = tickets.remove(ticket.trim());
        if (entry == null) {
            return Optional.empty();
        }
        if (!entry.expiresAt().isAfter(Instant.now())) {
            log.debug("Ticket WebSocket expirado descartado para usuario {}", entry.userId());
            return Optional.empty();
        }
        if (!expectedTenantId.equals(entry.tenantId())) {
            log.warn("Intento de usar ticket WebSocket de tenant {} para tenant {}", entry.tenantId(), expectedTenantId);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    @Scheduled(fixedDelayString = "${app.realtime.ws.ticket-cleanup-interval-ms:60000}")
    public void purgeExpiredTickets() {
        Instant now = Instant.now();
        tickets.entrySet().removeIf(e -> !e.getValue().expiresAt().isAfter(now));
    }

    public long getTicketTtlSeconds() {
        return ticketTtlSeconds;
    }

    public void setTicketTtlSeconds(long ticketTtlSeconds) {
        this.ticketTtlSeconds = ticketTtlSeconds;
    }

    private String generateToken() {
        byte[] bytes = new byte[TICKET_BYTE_LENGTH];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public record TicketEntry(
            UUID userId,
            UUID tenantId,
            TenantStaffRole staffRole,
            Instant expiresAt
    ) {}
}
