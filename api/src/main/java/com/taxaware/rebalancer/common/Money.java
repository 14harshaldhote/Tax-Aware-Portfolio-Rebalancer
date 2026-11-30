package com.taxaware.rebalancer.common;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Rounding rules in one place. Banker's rounding avoids a systematic upward bias across many lots. */
public final class Money {
    public static final int QTY_SCALE = 6;
    public static final int PRICE_SCALE = 6;
    public static final int CASH_SCALE = 2;

    private Money() {
    }

    public static BigDecimal cash(BigDecimal amount) {
        return amount.setScale(CASH_SCALE, RoundingMode.HALF_EVEN);
    }

    public static BigDecimal qty(BigDecimal quantity) {
        return quantity.setScale(QTY_SCALE, RoundingMode.HALF_EVEN);
    }
}
