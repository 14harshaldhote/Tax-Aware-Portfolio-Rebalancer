package com.taxaware.rebalancer.events;

import com.taxaware.rebalancer.optimization.TradesExecuted;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Publishes trades.executed once the approval has committed.
 *
 * <p>The event itself was written to the outbox inside the approval's transaction, so it can't be
 * lost: if this fast path fails (Redis down), {@link OutboxRelay} delivers it later. A rolled-back
 * approval never reaches this listener, and its outbox row rolled back with it.
 */
@Component
public class TradeEventsRelay {

    private final Outbox outbox;

    public TradeEventsRelay(Outbox outbox) {
        this.outbox = outbox;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTradesExecuted(TradesExecuted e) {
        if (e.outboxEvent() != null) {
            outbox.publishNow(e.outboxEvent());
        }
    }
}
