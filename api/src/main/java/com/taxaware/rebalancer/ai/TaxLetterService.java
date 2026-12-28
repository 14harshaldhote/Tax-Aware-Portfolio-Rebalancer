package com.taxaware.rebalancer.ai;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.signing.SignedRecordService;
import com.taxaware.rebalancer.tax.TaxSummaryService;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxSummary;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxYear;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;

/** A draft year-end letter about realised gains and losses, for an adviser to read before sending. */
@Service
public class TaxLetterService {

    static final String TASK = """
            Write a short year-end letter (about 150 to 220 words) from the adviser to the household about
            the tax year in the data: realised short-term and long-term gains or losses after netting, any
            loss used against ordinary income, losses carried forward to next year, dividends, wash-sale
            losses deferred, and the estimated tax. Start with "Dear" and the household name, end with
            "Your adviser". Add one closing line that this is a summary for review, not tax advice, and that
            their tax preparer has the final word.
            """;

    public record Letter(int year, String text, String source, String model, String heldBackReason, long logId) {
    }

    private final TaxSummaryService taxes;
    private final SignedRecordService records;
    private final AiWriter writer;

    public TaxLetterService(TaxSummaryService taxes, SignedRecordService records, AiWriter writer) {
        this.taxes = taxes;
        this.records = records;
        this.writer = writer;
    }

    public Letter letter(long portfolioId, Integer year) {
        // like the tax report: built only on records that pass their signature check
        records.requirePortfolioRecords(portfolioId);
        TaxSummary s = taxes.summary(portfolioId);
        TaxYear y = s.years().stream()
                .filter(t -> year == null || t.year() == year)
                .max(Comparator.comparingInt(TaxYear::year))
                .orElseThrow(() -> new NotFoundException("No tax year " + (year == null ? "" : year + " ") + "for this portfolio"));
        Map<String, Object> facts = facts(s, y);
        AiWriter.Written w = writer.write("TAX_LETTER", "tax:" + y.year(), portfolioId, TASK, facts, template(s, y));
        return new Letter(y.year(), w.text(), w.source().name(), w.model(), w.note(), w.logId());
    }

    static Map<String, Object> facts(TaxSummary s, TaxYear y) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("household", s.household());
        f.put("accounts", s.accounts().stream().map(a -> a.name() + " (" + a.accountType() + ")").toList());
        f.put("rateShortTerm", s.rateShortTerm());
        f.put("rateLongTerm", s.rateLongTerm());
        f.put("year", y.year());
        f.put("shortTermGains", y.shortTerm());
        f.put("longTermGains", y.longTerm());
        f.put("carriedInShortTerm", y.carryInShortTerm());
        f.put("carriedInLongTerm", y.carryInLongTerm());
        f.put("netShortTerm", y.netShortTerm());
        f.put("netLongTerm", y.netLongTerm());
        f.put("usedAgainstOrdinaryIncome", y.ordinaryIncomeOffset());
        f.put("carryForwardShortTerm", y.carryForwardShortTerm());
        f.put("carryForwardLongTerm", y.carryForwardLongTerm());
        f.put("dividends", y.dividends());
        f.put("washSaleDeferred", y.washSaleDeferred());
        f.put("washSaleLostInIra", y.washSaleLostInIra());
        f.put("estimatedTax", y.estimatedTax());
        return f;
    }

    static String template(TaxSummary s, TaxYear y) {
        String who = s.household() == null || s.household().isBlank() ? "client" : s.household();
        StringBuilder t = new StringBuilder();
        t.append("Dear ").append(who).append(",\n\n");
        t.append("Here is a summary of ").append(y.year()).append(" for your taxable accounts. ");
        t.append("After netting, short-term results come to ").append(signed(y.netShortTerm()))
                .append(" and long-term results to ").append(signed(y.netLongTerm())).append(". ");
        if (nz(y.ordinaryIncomeOffset()).signum() != 0) {
            t.append(money(nz(y.ordinaryIncomeOffset()).abs())).append(" of losses was used against ordinary income. ");
        }
        BigDecimal carry = nz(y.carryForwardShortTerm()).add(nz(y.carryForwardLongTerm()));
        if (carry.signum() != 0) {
            t.append("Losses carried forward to next year: ").append(money(nz(y.carryForwardShortTerm()).abs()))
                    .append(" short-term and ").append(money(nz(y.carryForwardLongTerm()).abs())).append(" long-term. ");
        }
        if (nz(y.dividends()).signum() != 0) {
            t.append("Dividends received: ").append(money(nz(y.dividends()))).append(". ");
        }
        if (nz(y.washSaleDeferred()).signum() != 0) {
            t.append(money(nz(y.washSaleDeferred()).abs()))
                    .append(" of losses was deferred by the wash-sale rule and added to the cost of the shares bought back. ");
        }
        BigDecimal tax = nz(y.estimatedTax());
        if (tax.signum() < 0) {
            t.append("These results lower your estimated tax by about ").append(money(tax.abs())).append(".\n\n");
        } else {
            t.append("The estimated tax on these results is ").append(money(tax)).append(".\n\n");
        }
        t.append("This is a summary for review, not tax advice; your tax preparer has the final word.\n\nYour adviser");
        return t.toString();
    }

    private static String signed(BigDecimal v) {
        BigDecimal x = nz(v);
        if (x.signum() == 0) {
            return "nothing";
        }
        return (x.signum() < 0 ? "a loss of " : "a gain of ") + money(x.abs());
    }

    private static String money(BigDecimal v) {
        return ExplainService.money(v);
    }

    private static BigDecimal nz(BigDecimal b) {
        return b == null ? BigDecimal.ZERO : b;
    }
}
