package com.taxaware.rebalancer.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.junit.jupiter.api.Test;

class NumberCheckTest {

    private final ObjectMapper json = new ObjectMapper();

    private NumberCheck data(Object o) {
        return new NumberCheck().add(json.valueToTree(o));
    }

    @Test
    void numbersShownTheWayPeopleWriteThemAreFound() {
        NumberCheck c = data(Map.of("trackingError", 0.02345, "tax", -12345.67, "value", 2_450_000));
        assertThat(c.unknown("Tracking error is 2.3% and tax falls by $12,346, on a $2.45 million account."))
                .isEmpty();
        assertThat(c.unknown("Tracking error is 2.35%.")).isEmpty();
    }

    @Test
    void madeUpNumbersAreReported() {
        NumberCheck c = data(Map.of("tax", -370));
        assertThat(c.unknown("It saves $370 now and $1,200 next year, a 15.5% gain.")).containsExactly("$1,200", "15.5");
    }

    @Test
    void smallCountsAndYearsAreWordsNotFigures() {
        assertThat(data(Map.of()).unknown("Two trades, 3 sales, in 2026.")).isEmpty();
    }

    @Test
    void numbersInTheQuestionCountAsKnown() {
        assertThat(data(Map.of()).addText("What if I give $5,000 to charity?").unknown("Giving $5,000 ...")).isEmpty();
    }

    @Test
    void tickersWithDigitsAreNotNumbers() {
        assertThat(data(Map.of()).unknown("BRK2 and X99 are tickers")).isEmpty();
    }
}
