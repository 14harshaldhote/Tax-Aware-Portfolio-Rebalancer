package com.taxaware.rebalancer.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Example;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;

/** Rounding rules for cash and quantities. Banker's rounding should leave no bias. */
class MoneyPropertiesTest {

    @Property
    void cashIsAlwaysTwoPlacesAndWithinHalfACent(@ForAll("raw") BigDecimal x) {
        BigDecimal c = Money.cash(x);
        assertThat(c.scale()).isEqualTo(Money.CASH_SCALE);
        assertThat(c.subtract(x).abs()).isLessThanOrEqualTo(new BigDecimal("0.005"));
    }

    @Property
    void roundingIsIdempotent(@ForAll("raw") BigDecimal x) {
        assertThat(Money.cash(Money.cash(x))).isEqualTo(Money.cash(x));
        assertThat(Money.qty(Money.qty(x))).isEqualTo(Money.qty(x));
    }

    @Property
    void roundingIsSymmetricAroundZero(@ForAll("raw") BigDecimal x) {
        assertThat(Money.cash(x.negate())).isEqualByComparingTo(Money.cash(x).negate());
    }

    /**
     * Every half-cent from $0.005 to $99.995: rounding half-up adds half a cent to each one, $50
     * in total; banker's rounding sends half up and half down, so the total doesn't drift.
     */
    @Example
    void halfCentsDoNotDriftUpward() {
        BigDecimal exact = BigDecimal.ZERO;
        BigDecimal halfEven = BigDecimal.ZERO;
        BigDecimal halfUp = BigDecimal.ZERO;
        for (int cents = 0; cents < 10_000; cents++) {
            BigDecimal x = BigDecimal.valueOf(cents * 10L + 5, 3);
            exact = exact.add(x);
            halfEven = halfEven.add(Money.cash(x));
            halfUp = halfUp.add(x.setScale(2, RoundingMode.HALF_UP));
        }
        assertThat(halfEven).isEqualByComparingTo(exact);
        assertThat(halfUp.subtract(exact)).isEqualByComparingTo(new BigDecimal("50.00"));
    }

    @Example
    void tiesGoToTheEvenCent() {
        List<String[]> cases = List.of(
                new String[] {"0.125", "0.12"}, new String[] {"0.135", "0.14"},
                new String[] {"-0.125", "-0.12"}, new String[] {"2.5050", "2.50"});
        for (String[] c : cases) {
            assertThat(Money.cash(new BigDecimal(c[0]))).isEqualTo(new BigDecimal(c[1]));
        }
    }

    @Provide
    Arbitrary<BigDecimal> raw() {
        return Arbitraries.bigDecimals().between(new BigDecimal("-1000000000"), new BigDecimal("1000000000"))
                .ofScale(9);
    }
}
