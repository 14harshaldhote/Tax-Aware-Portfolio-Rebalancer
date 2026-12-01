package com.taxaware.rebalancer.tax;

import java.math.BigDecimal;

/**
 * One tax year of US capital-gain netting (Schedule D), as a pure function.
 *
 * <ol>
 *   <li>Add last year's carryforward to this year's short-term and long-term results; each keeps
 *       its character.</li>
 *   <li>A net loss on one side offsets a net gain on the other.</li>
 *   <li>Net gains are taxed: short-term as ordinary income, long-term at the lower rate.</li>
 *   <li>A net loss offsets up to $3,000 of ordinary income ($1,500 married filing separately),
 *       short-term loss first. The rest carries forward indefinitely, keeping its character.</li>
 * </ol>
 */
public final class CapitalLossNetting {

    public static final BigDecimal ORDINARY_OFFSET_LIMIT = new BigDecimal("3000");

    /**
     * @param netShortTerm  short-term result after carryforward and cross-netting (may be negative only if the year lost money)
     * @param ordinaryOffset loss used against ordinary income this year (0 to 3,000)
     * @param carryShortTerm short-term loss carried into next year (zero or negative)
     */
    public record Year(BigDecimal shortTerm, BigDecimal longTerm, BigDecimal carryInShortTerm,
                       BigDecimal carryInLongTerm, BigDecimal netShortTerm, BigDecimal netLongTerm,
                       BigDecimal ordinaryOffset, BigDecimal carryShortTerm, BigDecimal carryLongTerm) {

        /** Gains that are taxed this year (zero when the year nets to a loss). */
        public BigDecimal taxableShortTerm() {
            return netShortTerm.max(BigDecimal.ZERO);
        }

        public BigDecimal taxableLongTerm() {
            return netLongTerm.max(BigDecimal.ZERO);
        }
    }

    private CapitalLossNetting() {
    }

    public static Year net(BigDecimal shortTerm, BigDecimal longTerm, BigDecimal carryShortTerm,
                           BigDecimal carryLongTerm, BigDecimal limit) {
        BigDecimal st = shortTerm.add(carryShortTerm);
        BigDecimal lt = longTerm.add(carryLongTerm);
        // A loss on one side absorbs a gain on the other.
        if (st.signum() < 0 && lt.signum() > 0) {
            BigDecimal m = st.negate().min(lt);
            st = st.add(m);
            lt = lt.subtract(m);
        } else if (lt.signum() < 0 && st.signum() > 0) {
            BigDecimal m = lt.negate().min(st);
            lt = lt.add(m);
            st = st.subtract(m);
        }
        BigDecimal netSt = st;
        BigDecimal netLt = lt;
        BigDecimal total = st.add(lt);
        BigDecimal offset = BigDecimal.ZERO;
        BigDecimal carrySt = BigDecimal.ZERO;
        BigDecimal carryLt = BigDecimal.ZERO;
        if (total.signum() < 0) {
            offset = total.negate().min(limit);
            // The deduction uses up short-term loss first.
            BigDecimal fromSt = st.signum() < 0 ? st.negate().min(offset) : BigDecimal.ZERO;
            carrySt = st.signum() < 0 ? st.add(fromSt) : BigDecimal.ZERO;
            carryLt = lt.signum() < 0 ? lt.add(offset.subtract(fromSt)) : BigDecimal.ZERO;
        }
        return new Year(shortTerm, longTerm, carryShortTerm, carryLongTerm, netSt, netLt, offset, carrySt, carryLt);
    }
}
