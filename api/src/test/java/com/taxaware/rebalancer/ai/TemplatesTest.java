package com.taxaware.rebalancer.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.quant.QuantDtos.Buy;
import com.taxaware.rebalancer.quant.QuantDtos.LotSale;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxSummary;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxYear;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The built-in wording: what people read when Claude is off or held back. */
class TemplatesTest {

    private static RunView run(String tax, String harvested, List<LotSale> sells, List<Buy> buys) {
        OptimizeResult p = new OptimizeResult(1, LocalDate.of(2026, 1, 2), 0.05, "COMPLETED", "ok", 0.0312, 0.0088,
                new BigDecimal(tax), BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal(harvested), 0.1, BigDecimal.TEN, sells, buys, null);
        return new RunView(7L, 1L, null, null, null, null, null, null, null, null, null, null, p, 2L, null, null);
    }

    private static LotSale sale(String ticker, String term, String gain) {
        return new LotSale(1, 1, ticker, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE, new BigDecimal(gain), term);
    }

    @Test
    void aTaxCuttingProposal() {
        List<LotSale> sells = List.of(sale("AAPL", "ST", "-3000"), sale("AAPL", "ST", "-2000"));
        String t = ExplainService.template(run("-1234.5", "-5000", sells,
                List.of(new Buy(2, "MSFT", BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE))));
        assertThat(t).contains("sells from 1 holding (AAPL) and buys 1 (MSFT)", "from 3.1% to 0.9%",
                "lowers this year's estimated tax by about $1,235", "books $5,000 of losses", "estimated at $0");
        assertThat(ExplainService.sells(run("0", "0", sells, List.of()).proposal()))
                .singleElement().satisfies(r -> assertThat(r.get("realizedGain")).isEqualTo(new BigDecimal("-5000")));
    }

    @Test
    void aTaxAddingProposalWithManyNames() {
        List<LotSale> sells = new ArrayList<>();
        for (String t : List.of("A", "B", "C", "D", "E", "F", "G")) {
            sells.add(sale(t, "LT", "100"));
        }
        String t = ExplainService.template(run("50", "0", sells, null));
        assertThat(t).contains("sells from 7 holdings (A, B, C, D, E and 2 more) and buys nothing",
                "adds about $50");
        assertThat(ExplainService.template(run("0", "0", List.of(), List.of())))
                .contains("sells nothing and buys nothing", "no estimated tax effect");
    }

    private static TaxYear year(String netSt, String netLt, String offset, String cfSt, String cfLt, String div, String wash) {
        return new TaxYear(2026, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, new BigDecimal(netSt),
                new BigDecimal(netLt), new BigDecimal(offset), new BigDecimal(cfSt), new BigDecimal(cfLt), new BigDecimal(div),
                new BigDecimal(wash), BigDecimal.ZERO, new BigDecimal("812.40"));
    }

    @Test
    void aLetterWithEverything() {
        TaxSummary s = new TaxSummary(1L, "Chen household", List.of(), new BigDecimal("0.37"), new BigDecimal("0.2"), List.of());
        String t = TaxLetterService.template(s, year("-4000", "2500", "-3000", "-1000", "0", "120", "75"));
        assertThat(t).startsWith("Dear Chen household,").contains("a loss of $4,000", "a gain of $2,500", "$3,000 of losses was used",
                "$1,000 short-term and $0 long-term", "Dividends received: $120", "$75 of losses was deferred", "$812", "not tax advice");
        assertThat(TaxLetterService.facts(s, year("0", "0", "0", "0", "0", "0", "0"))).containsEntry("household", "Chen household");
    }

    @Test
    void aQuietLetter() {
        TaxSummary s = new TaxSummary(1L, null, List.of(), BigDecimal.ONE, BigDecimal.ONE, List.of());
        String t = TaxLetterService.template(s, year("100", "0", "0", "0", "0", "0", "0"));
        assertThat(TaxLetterService.template(s, new TaxYear(2026, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, new BigDecimal("-1110"))))
                .contains("long-term results to nothing", "lower your estimated tax by about $1,110");
        assertThat(t).startsWith("Dear client,").doesNotContain("carried forward", "Dividends", "wash-sale");
    }
}
