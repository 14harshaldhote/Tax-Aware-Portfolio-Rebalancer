package com.taxaware.rebalancer.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PriceHistoryService.PriceHistory;
import com.taxaware.rebalancer.portfolio.PriceHistoryService.SecurityPrices;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class FlagsServiceTest {

    private static PriceHistory history(List<BigDecimal> closes) {
        List<LocalDate> dates = new ArrayList<>();
        for (int i = 0; i < closes.size(); i++) {
            dates.add(LocalDate.of(2025, 1, 1).plusDays(i));
        }
        return new PriceHistory(1, dates, List.of(new SecurityPrices(1, "AAPL", "Apple", "Tech", BigDecimal.TEN, closes)), List.of());
    }

    /** Calm moves of +-step, then the last {@code wild} days move +-wildStep. */
    private static List<BigDecimal> series(int days, double step, int wild, double wildStep) {
        List<BigDecimal> out = new ArrayList<>();
        double p = 100;
        for (int i = 0; i < days; i++) {
            double s = i >= days - wild ? wildStep : step;
            p *= i % 2 == 0 ? 1 + s : 1 / (1 + s);
            out.add(BigDecimal.valueOf(p));
        }
        return out;
    }

    private static Holding holding(String ticker, double weight, double benchmark) {
        return new Holding(1L, ticker, ticker, "Tech", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.valueOf(weight),
                BigDecimal.valueOf(benchmark), BigDecimal.valueOf(weight - benchmark), BigDecimal.ONE, BigDecimal.ZERO, 1);
    }

    @Test
    void calmPricesRaiseNoSwingFlag() {
        assertThat(FlagsService.swings(history(series(300, 0.01, 0, 0)))).isEmpty();
    }

    @Test
    void aWildMonthRaisesAWarning() {
        var f = FlagsService.swings(history(series(300, 0.01, 21, 0.03)));
        assertThat(f).singleElement().satisfies(x -> {
            assertThat(x.kind()).isEqualTo("SWINGS");
            assertThat(x.severity()).isEqualTo(FlagsService.Severity.WARN);
            assertThat(x.numbers().get("ratio")).isGreaterThan(2);
        });
    }

    @Test
    void aSomewhatBusierMonthIsANote() {
        var f = FlagsService.swings(history(series(300, 0.01, 21, 0.017)));
        assertThat(f).singleElement().extracting(FlagsService.Flag::severity).isEqualTo(FlagsService.Severity.INFO);
    }

    @Test
    void tooLittleHistoryRaisesNothing() {
        assertThat(FlagsService.swings(history(series(40, 0.01, 21, 0.05)))).isEmpty();
        assertThat(FlagsService.bigMoves(history(series(40, 0.01, 1, 0.5)))).isEmpty();
    }

    @Test
    void gapsAreFilledWithTheLastClose() {
        double[] f = FlagsService.filled(Arrays.asList(null, BigDecimal.ONE, null, BigDecimal.TEN));
        assertThat(f).containsExactly(1, 1, 1, 10);
        assertThat(FlagsService.returns(new double[] {0, 1, 2})).containsExactly(1.0);
        assertThat(FlagsService.sd(new double[] {1}, 0, 1)).isZero();
    }

    @Test
    void driftAndConcentration() {
        List<Holding> h = List.of(holding("AAPL", 0.15, 0.07), holding("XOM", 0.01, 0.05), holding("MSFT", 0.06, 0.055));
        assertThat(FlagsService.drift(h)).extracting(FlagsService.Flag::ticker).containsExactly("AAPL", "XOM");
        assertThat(FlagsService.drift(h).get(0).severity()).isEqualTo(FlagsService.Severity.WARN);
        assertThat(FlagsService.drift(h).get(1).title()).contains("below");
        assertThat(FlagsService.concentration(h)).extracting(FlagsService.Flag::ticker).containsExactly("AAPL");
    }
}
