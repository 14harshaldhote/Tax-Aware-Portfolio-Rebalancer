package com.taxaware.rebalancer.events;

/**
 * Redis Stream names shared with the quant engine (app/events.py). One stream per event type.
 *
 * <p>Streams rather than Pub/Sub because messages are stored: a consumer group tracks what each
 * reader acknowledged, so a crashed worker gets its message again and two workers share the load.
 */
public final class Streams {

    /** API to quant worker: solve this proposal. */
    public static final String OPTIMIZATION_REQUESTED = "optimization.requested";
    /** Quant worker to API: a proposal finished (COMPLETED or FAILED). */
    public static final String OPTIMIZATION_COMPLETED = "optimization.completed";
    /** Price loader to API: new end-of-day prices, so price-dependent caches are stale. */
    public static final String PRICES_LOADED = "prices.eod.loaded";
    /** API to anyone interested (audit, notifications): an approved proposal was traded. */
    public static final String TRADES_EXECUTED = "trades.executed";

    /** Consumer group the API reads with. */
    public static final String API_GROUP = "api";

    /** Keep about this many entries per stream; Redis trims older ones in whole blocks. */
    static final long MAX_LEN = 10_000;

    private Streams() {
    }
}
