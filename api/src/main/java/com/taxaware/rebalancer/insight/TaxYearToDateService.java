package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.NotFoundException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * This calendar year's tax picture for one account, from its closed lots: what was realised short
 * and long term, how much loss was harvested and what that is worth at the account's rates, and how
 * much of the yearly gains budget is used. Gains are the taxable amounts (economic gain plus any loss
 * the wash-sale rule disallowed).
 */
@Service
public class TaxYearToDateService {

    public record TaxYtd(int year, BigDecimal shortTermGains, BigDecimal shortTermLosses, BigDecimal longTermGains,
                         BigDecimal longTermLosses, BigDecimal netShortTerm, BigDecimal netLongTerm, BigDecimal netGains,
                         BigDecimal lossesHarvested, BigDecimal estimatedTaxSaved, BigDecimal harvestingYield,
                         BigDecimal gainBudget, BigDecimal budgetUsed, int closures) {
    }

    private record Totals(BigDecimal gains, BigDecimal losses, int count) {
    }

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public TaxYearToDateService(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public TaxYtd yearToDate(long portfolioId, BigDecimal accountValue) {
        int year = LocalDate.now().getYear();
        Map<String, Object> p = portfolioRow(portfolioId);
        BigDecimal rateSt = (BigDecimal) p.get("tax_rate_st");
        BigDecimal rateLt = (BigDecimal) p.get("tax_rate_lt");
        BigDecimal budget = (BigDecimal) p.get("gain_budget");

        Map<String, Totals> byTerm = new HashMap<>();
        jdbc.query("""
                SELECT c.term,
                       coalesce(sum(greatest(c.realized_gain + c.disallowed_loss, 0)), 0) AS gains,
                       coalesce(sum(least(c.realized_gain + c.disallowed_loss, 0)), 0) AS losses,
                       count(*) AS n
                FROM lot_closure c JOIN trade t ON t.id = c.trade_id
                WHERE t.portfolio_id = ? AND t.trade_date >= make_date(?, 1, 1) AND t.trade_date < make_date(? + 1, 1, 1)
                GROUP BY c.term
                """, rs -> {
                    byTerm.put(rs.getString("term"), new Totals(rs.getBigDecimal("gains"), rs.getBigDecimal("losses"),
                            rs.getInt("n")));
                }, portfolioId, year, year);
        Totals st = byTerm.getOrDefault("ST", new Totals(BigDecimal.ZERO, BigDecimal.ZERO, 0));
        Totals lt = byTerm.getOrDefault("LT", new Totals(BigDecimal.ZERO, BigDecimal.ZERO, 0));

        BigDecimal netSt = st.gains().add(st.losses());
        BigDecimal netLt = lt.gains().add(lt.losses());
        BigDecimal net = netSt.add(netLt);
        BigDecimal harvested = st.losses().add(lt.losses()).negate();
        BigDecimal saved = st.losses().negate().multiply(rateSt).add(lt.losses().negate().multiply(rateLt));
        BigDecimal yield = accountValue != null && accountValue.signum() > 0
                ? harvested.divide(accountValue, 6, RoundingMode.HALF_EVEN) : BigDecimal.ZERO;
        BigDecimal used = budget == null || budget.signum() == 0 ? null
                : net.max(BigDecimal.ZERO).divide(budget, 4, RoundingMode.HALF_EVEN);
        return new TaxYtd(year, cash(st.gains()), cash(st.losses()), cash(lt.gains()), cash(lt.losses()), cash(netSt),
                cash(netLt), cash(net), cash(harvested), cash(saved), yield, budget, used, st.count() + lt.count());
    }

    /** Set or clear (null) the yearly gains budget. Audited with the old and new values. */
    @Transactional
    public void setBudget(long portfolioId, BigDecimal budget) {
        BigDecimal before = (BigDecimal) portfolioRow(portfolioId).get("gain_budget");
        jdbc.update("UPDATE portfolio SET gain_budget = ? WHERE id = ?", budget, portfolioId);
        Map<String, Object> details = new HashMap<>();
        details.put("before", before);
        details.put("after", budget);
        audit.record("GAIN_BUDGET_SET", "portfolio", portfolioId, portfolioId, details);
    }

    private Map<String, Object> portfolioRow(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT tax_rate_st, tax_rate_lt, gain_budget FROM portfolio WHERE id = ?", id);
        if (rows.isEmpty()) {
            throw new NotFoundException("Portfolio " + id + " not found");
        }
        return rows.getFirst();
    }

    private static BigDecimal cash(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_EVEN);
    }
}
