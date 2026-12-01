package com.taxaware.rebalancer.optimization;

import com.taxaware.rebalancer.events.Outbox;
import java.util.List;

/**
 * In-process event raised inside the approval transaction. Its Redis message is already in the
 * outbox ({@code outboxEvent}); the listener only publishes it after commit.
 */
public record TradesExecuted(long runId, long portfolioId, int sells, int buys, List<Long> tradeIds,
                             Outbox.Event outboxEvent) {
}
