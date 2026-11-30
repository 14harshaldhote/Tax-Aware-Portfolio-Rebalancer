package com.taxaware.rebalancer.lot;

import java.time.LocalDate;

/**
 * US holding-period rule: a lot held for more than one year is long-term (lower tax rate);
 * otherwise short-term. Bought 2024-03-15: selling on 2025-03-15 is still short-term,
 * 2025-03-16 is the first long-term day.
 */
public enum TaxTerm {
    ST,
    LT;

    public static TaxTerm of(LocalDate acquiredOn, LocalDate soldOn) {
        return soldOn.isAfter(acquiredOn.plusYears(1)) ? LT : ST;
    }
}
