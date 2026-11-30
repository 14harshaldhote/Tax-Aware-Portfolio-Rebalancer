package com.taxaware.rebalancer.lot;

import java.math.BigDecimal;

/** "Take this many shares from this lot." The output of a {@link LotSelector}. */
public record LotAllocation(TaxLot lot, BigDecimal quantity) {
}
