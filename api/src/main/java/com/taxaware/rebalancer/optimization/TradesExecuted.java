package com.taxaware.rebalancer.optimization;

import java.util.List;

/** In-process event raised inside the approval transaction; relayed to Redis only after commit. */
public record TradesExecuted(long runId, long portfolioId, int sells, int buys, List<Long> tradeIds) {
}
