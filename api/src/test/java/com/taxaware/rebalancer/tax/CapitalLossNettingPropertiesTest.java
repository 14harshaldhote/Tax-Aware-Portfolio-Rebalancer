package com.taxaware.rebalancer.tax;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/**
 * Schedule D netting rules that must hold for any year: no dollar of gain or loss appears or
 * disappears, losses keep their character, and the ordinary-income offset stays within the limit.
 */
class CapitalLossNettingPropertiesTest {

    private static final BigDecimal LIMIT = CapitalLossNetting.ORDINARY_OFFSET_LIMIT;

    /** Taxable gain, minus the offset and carryforward, equals everything that went in. */
    @Property
    void nothingIsCreatedOrLost(@ForAll("amount") BigDecimal st, @ForAll("amount") BigDecimal lt,
                                @ForAll("carry") BigDecimal carrySt, @ForAll("carry") BigDecimal carryLt) {
        CapitalLossNetting.Year y = CapitalLossNetting.net(st, lt, carrySt, carryLt, LIMIT);
        BigDecimal in = st.add(lt).add(carrySt).add(carryLt);
        BigDecimal out = y.taxableShortTerm().add(y.taxableLongTerm())
                .subtract(y.ordinaryOffset())
                .add(y.carryShortTerm()).add(y.carryLongTerm());
        assertThat(out).isEqualByComparingTo(in);
    }

    @Property
    void offsetIsBetweenZeroAndTheLimit(@ForAll("amount") BigDecimal st, @ForAll("amount") BigDecimal lt,
                                        @ForAll("carry") BigDecimal carrySt, @ForAll("carry") BigDecimal carryLt) {
        CapitalLossNetting.Year y = CapitalLossNetting.net(st, lt, carrySt, carryLt, LIMIT);
        assertThat(y.ordinaryOffset()).isBetween(BigDecimal.ZERO, LIMIT);
    }

    @Property
    void carryforwardsAreNeverGains(@ForAll("amount") BigDecimal st, @ForAll("amount") BigDecimal lt,
                                    @ForAll("carry") BigDecimal carrySt, @ForAll("carry") BigDecimal carryLt) {
        CapitalLossNetting.Year y = CapitalLossNetting.net(st, lt, carrySt, carryLt, LIMIT);
        assertThat(y.carryShortTerm().signum()).isLessThanOrEqualTo(0);
        assertThat(y.carryLongTerm().signum()).isLessThanOrEqualTo(0);
    }

    /** You can't both pay tax on a gain and carry a loss forward in the same year. */
    @Property
    void aYearIsEitherTaxedOrCarried(@ForAll("amount") BigDecimal st, @ForAll("amount") BigDecimal lt,
                                     @ForAll("carry") BigDecimal carrySt, @ForAll("carry") BigDecimal carryLt) {
        CapitalLossNetting.Year y = CapitalLossNetting.net(st, lt, carrySt, carryLt, LIMIT);
        boolean taxed = y.taxableShortTerm().signum() > 0 || y.taxableLongTerm().signum() > 0;
        boolean carried = y.carryShortTerm().signum() < 0 || y.carryLongTerm().signum() < 0
                || y.ordinaryOffset().signum() > 0;
        assertThat(taxed && carried).isFalse();
    }

    /** A pure long-term loss can never turn into a short-term carryforward, and the reverse. */
    @Property
    void lossesKeepTheirCharacter(@ForAll("loss") BigDecimal loss, @ForAll boolean shortTerm) {
        BigDecimal st = shortTerm ? loss : BigDecimal.ZERO;
        BigDecimal lt = shortTerm ? BigDecimal.ZERO : loss;
        CapitalLossNetting.Year y = CapitalLossNetting.net(st, lt, BigDecimal.ZERO, BigDecimal.ZERO, LIMIT);
        assertThat(shortTerm ? y.carryLongTerm() : y.carryShortTerm()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Provide
    Arbitrary<BigDecimal> amount() {
        return Arbitraries.longs().between(-5_000_000L, 5_000_000L).map(c -> BigDecimal.valueOf(c, 2));
    }

    @Provide
    Arbitrary<BigDecimal> carry() {
        return Arbitraries.longs().between(-2_000_000L, 0L).map(c -> BigDecimal.valueOf(c, 2));
    }

    @Provide
    Arbitrary<BigDecimal> loss() {
        return Arbitraries.longs().between(-5_000_000L, -1L).map(c -> BigDecimal.valueOf(c, 2));
    }
}
