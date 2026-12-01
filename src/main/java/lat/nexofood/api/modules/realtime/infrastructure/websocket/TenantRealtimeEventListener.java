package lat.nexofood.api.modules.realtime.infrastructure.websocket;

import lat.nexofood.api.modules.realtime.domain.TenantRealtimeEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class TenantRealtimeEventListener {

    private final TenantRealtimeWebSocketHandler webSocketHandler;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTenantRealtimeEvent(TenantRealtimeEvent event) {
        webSocketHandler.broadcast(event);
    }
}
