package com.taxaware.rebalancer.lot;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class TaxTermTest {

    private final LocalDate bought = LocalDate.parse("2024-03-15");

    @Test
    void exactlyOneYearIsStillShortTerm() {
        assertThat(TaxTerm.of(bought, LocalDate.parse("2025-03-15"))).isEqualTo(TaxTerm.ST);
    }

    @Test
    void oneYearAndOneDayIsLongTerm() {
        assertThat(TaxTerm.of(bought, LocalDate.parse("2025-03-16"))).isEqualTo(TaxTerm.LT);
    }

    @Test
    void leapDayPurchaseBecomesLongTermAfterTheAnniversary() {
        LocalDate leap = LocalDate.parse("2024-02-29");
        assertThat(TaxTerm.of(leap, LocalDate.parse("2025-02-28"))).isEqualTo(TaxTerm.ST);
        assertThat(TaxTerm.of(leap, LocalDate.parse("2025-03-01"))).isEqualTo(TaxTerm.LT);
    }
}
