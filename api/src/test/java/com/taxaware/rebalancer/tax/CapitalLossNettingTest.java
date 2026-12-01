package com.taxaware.rebalancer.tax;

import static org.assertj.core.api.Assertions.assertThat;

import com.taxaware.rebalancer.tax.CapitalLossNetting.Year;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Schedule D netting, case by case. */
class CapitalLossNettingTest {

    private static Year net(String st, String lt, String carrySt, String carryLt) {
        return CapitalLossNetting.net(new BigDecimal(st), new BigDecimal(lt), new BigDecimal(carrySt),
                new BigDecimal(carryLt), CapitalLossNetting.ORDINARY_OFFSET_LIMIT);
    }

    @Test
    void gainsOnBothSidesAreAllTaxable() {
        Year y = net("1000", "2000", "0", "0");
        assertThat(y.taxableShortTerm()).isEqualByComparingTo("1000");
        assertThat(y.taxableLongTerm()).isEqualByComparingTo("2000");
        assertThat(y.ordinaryOffset()).isZero();
    }

    @Test
    void aLongTermLossAbsorbsAShortTermGain() {
        Year y = net("5000", "-2000", "0", "0");
        assertThat(y.taxableShortTerm()).isEqualByComparingTo("3000");
        assertThat(y.taxableLongTerm()).isZero();
        assertThat(y.carryShortTerm().add(y.carryLongTerm())).isZero();
    }

    @Test
    void aBigShortTermLossOffsetsGainsThenThreeThousandThenCarries() {
        Year y = net("-10000", "2000", "0", "0");
        assertThat(y.netShortTerm()).isEqualByComparingTo("-8000");
        assertThat(y.ordinaryOffset()).isEqualByComparingTo("3000");
        assertThat(y.carryShortTerm()).isEqualByComparingTo("-5000");
        assertThat(y.carryLongTerm()).isZero();
    }

    @Test
    void theCarryforwardIsUsedUpOverTheFollowingYears() {
        Year next = net("1000", "0", "-5000", "0");
        assertThat(next.ordinaryOffset()).isEqualByComparingTo("3000");
        assertThat(next.carryShortTerm()).isEqualByComparingTo("-1000");
        Year after = net("0", "4000", next.carryShortTerm().toPlainString(), "0");
        assertThat(after.taxableLongTerm()).isEqualByComparingTo("3000");   // the last 1,000 of loss is gone
        assertThat(after.carryShortTerm()).isZero();
    }

    @Test
    void theDeductionUsesShortTermLossFirstAndEachSideKeepsItsCharacter() {
        Year y = net("-1000", "-4000", "0", "0");
        assertThat(y.ordinaryOffset()).isEqualByComparingTo("3000");
        assertThat(y.carryShortTerm()).isZero();
        assertThat(y.carryLongTerm()).isEqualByComparingTo("-2000");
    }

    @Test
    void aSmallLossIsFullyDeducted() {
        Year y = net("-800", "0", "0", "0");
        assertThat(y.ordinaryOffset()).isEqualByComparingTo("800");
        assertThat(y.carryShortTerm()).isZero();
    }
}
