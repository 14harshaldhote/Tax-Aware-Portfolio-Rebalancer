package com.taxaware.rebalancer.events;

import com.taxaware.rebalancer.optimization.TradesExecuted;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Publishes trades.executed once the approval has committed.
 *
 * <p>Best effort: if Redis is down the trades still stand and only the notification is lost. When
 * every event must arrive, the stronger pattern is a transactional outbox (write the event to a
 * table in the same transaction, relay it later); noted as a next step.
 */
@Component
public class TradeEventsRelay {

    private static final Logger log = LoggerFactory.getLogger(TradeEventsRelay.class);

    private final StreamPublisher streams;

    public TradeEventsRelay(StreamPublisher streams) {
        this.streams = streams;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTradesExecuted(TradesExecuted e) {
        try {
            streams.publish(Streams.TRADES_EXECUTED, Map.of("run_id", e.runId(), "portfolio_id", e.portfolioId(),
                    "sells", e.sells(), "buys", e.buys(), "trade_ids", e.tradeIds().toString()));
        } catch (RuntimeException ex) {
            log.warn("Could not publish trades.executed for run {}: {}", e.runId(), ex.getMessage());
        }
    }
}
