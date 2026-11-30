package com.taxaware.rebalancer.portfolio;

/**
 * Which lots a sell consumes first.
 * FIFO: oldest first (the simple default). HIFO: highest cost basis first, which realises the
 * smallest gain or the largest loss for the same sale.
 */
public enum LotMethod {
    FIFO,
    HIFO
}
