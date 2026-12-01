package com.taxaware.rebalancer.tax;

import com.taxaware.rebalancer.common.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The household's tax picture, year by year: realised gains by term (after wash-sale deferrals),
 * netting, the $3,000 ordinary-income offset, the loss carried forward, dividend income and an
 * estimated tax bill. Only TAXABLE accounts count; IRA activity is tax-deferred.
 *
 * <p>Nothing is stored: each year's carryforward is recomputed from the first year with activity,
 * so a late correction (say, a wash sale found by a later purchase) flows through every year after it.
 */
@Service
public class TaxSummaryService {

    public record Account(long id, String name, String accountType) {
    }

    public record TaxYear(int year, BigDecimal shortTerm, BigDecimal longTerm, BigDecimal carryInShortTerm,
                          BigDecimal carryInLongTerm, BigDecimal netShortTerm, BigDecimal netLongTerm,
                          BigDecimal ordinaryIncomeOffset, BigDecimal carryForwardShortTerm,
                          BigDecimal carryForwardLongTerm, BigDecimal dividends, BigDecimal washSaleDeferred,
                          BigDecimal washSaleLostInIra, BigDecimal estimatedTax) {
    }

    public record TaxSummary(Long householdId, String household, List<Account> accounts, BigDecimal rateShortTerm,
                             BigDecimal rateLongTerm, List<TaxYear> years) {
    }

    public record WashSaleView(long id, OffsetDateTime matchedAt, String ticker, LocalDate saleDate,
                               long lossPortfolioId, long replacementLotId, long replacementPortfolioId,
                               LocalDate replacementBought, BigDecimal shares, BigDecimal disallowedLoss,
                               boolean permanent) {
    }

    private final JdbcTemplate jdbc;

    public TaxSummaryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public TaxSummary summary(long portfolioId) {
        Long household = jdbc.queryForObject("SELECT household_id FROM portfolio WHERE id = ?", Long.class, portfolioId);
        String name = household == null ? null
                : jdbc.queryForObject("SELECT name FROM household WHERE id = ?", String.class, household);
        List<Account> accounts = jdbc.query("""
                SELECT id, name, account_type FROM portfolio WHERE household_id = ? OR id = ? ORDER BY id
                """, (rs, i) -> new Account(rs.getLong(1), rs.getString(2), rs.getString(3)), household, portfolioId);
        // The rates of the household's first taxable account stand for the taxpayer's brackets.
        Map<String, Object> rates = jdbc.queryForMap("""
                SELECT tax_rate_st, tax_rate_lt FROM portfolio
                WHERE (household_id = ? OR id = ?) ORDER BY (account_type = 'TAXABLE') DESC, id LIMIT 1
                """, household, portfolioId);
        BigDecimal rateSt = (BigDecimal) rates.get("tax_rate_st");
        BigDecimal rateLt = (BigDecimal) rates.get("tax_rate_lt");

        Map<Integer, BigDecimal[]> gains = new HashMap<>();          // year -> {ST, LT}
        jdbc.query("""
                SELECT EXTRACT(YEAR FROM t.trade_date)::int, c.term, SUM(c.realized_gain + c.disallowed_loss)
                FROM lot_closure c JOIN trade t ON t.id = c.trade_id JOIN portfolio p ON p.id = t.portfolio_id
                WHERE (p.household_id = ? OR p.id = ?) AND p.account_type = 'TAXABLE'
                GROUP BY 1, 2
                """, rs -> {
            BigDecimal[] g = gains.computeIfAbsent(rs.getInt(1), y -> new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
            g["ST".equals(rs.getString(2)) ? 0 : 1] = rs.getBigDecimal(3);
        }, household, portfolioId);
        Map<Integer, BigDecimal> dividends = sumByYear("""
                SELECT EXTRACT(YEAR FROM a.ex_date)::int, SUM(x.cash_amount)
                FROM corporate_action_application x JOIN corporate_action a ON a.id = x.action_id
                JOIN portfolio p ON p.id = x.portfolio_id
                WHERE (p.household_id = ? OR p.id = ?) AND p.account_type = 'TAXABLE' GROUP BY 1
                """, household, portfolioId);
        Map<Integer, BigDecimal> deferred = sumByYear(washSql(false), household, portfolioId);
        Map<Integer, BigDecimal> lost = sumByYear(washSql(true), household, portfolioId);

        TreeSet<Integer> years = new TreeSet<>(gains.keySet());
        years.addAll(dividends.keySet());
        List<TaxYear> out = new ArrayList<>();
        BigDecimal carrySt = BigDecimal.ZERO;
        BigDecimal carryLt = BigDecimal.ZERO;
        if (!years.isEmpty()) {
            for (int y = years.first(); y <= years.last(); y++) {
                BigDecimal[] g = gains.getOrDefault(y, new BigDecimal[]{BigDecimal.ZERO, BigDecimal.ZERO});
                var n = CapitalLossNetting.net(g[0], g[1], carrySt, carryLt, CapitalLossNetting.ORDINARY_OFFSET_LIMIT);
                BigDecimal div = dividends.getOrDefault(y, BigDecimal.ZERO);
                // Dividends taxed at the long-term rate (qualified); the offset saves tax at the ordinary rate.
                BigDecimal tax = n.taxableShortTerm().multiply(rateSt).add(n.taxableLongTerm().multiply(rateLt))
                        .add(div.multiply(rateLt)).subtract(n.ordinaryOffset().multiply(rateSt));
                out.add(new TaxYear(y, Money.cash(g[0]), Money.cash(g[1]), Money.cash(carrySt), Money.cash(carryLt),
                        Money.cash(n.netShortTerm()), Money.cash(n.netLongTerm()), Money.cash(n.ordinaryOffset()),
                        Money.cash(n.carryShortTerm()), Money.cash(n.carryLongTerm()), Money.cash(div),
                        Money.cash(deferred.getOrDefault(y, BigDecimal.ZERO)),
                        Money.cash(lost.getOrDefault(y, BigDecimal.ZERO)), Money.cash(tax)));
                carrySt = n.carryShortTerm();
                carryLt = n.carryLongTerm();
            }
        }
        return new TaxSummary(household, name, accounts, rateSt, rateLt, out);
    }

    @Transactional(readOnly = true)
    public List<WashSaleView> washSales(long portfolioId) {
        return jdbc.query("""
                SELECT w.id, w.created_at, s.ticker, t.trade_date, t.portfolio_id, w.replacement_lot_id, r.portfolio_id,
                       r.acquired_on, w.shares, w.disallowed_loss, w.permanent
                FROM wash_sale_event w
                JOIN lot_closure c ON c.id = w.loss_closure_id
                JOIN trade t ON t.id = c.trade_id
                JOIN security s ON s.id = t.security_id
                JOIN tax_lot r ON r.id = w.replacement_lot_id
                WHERE w.household_id = (SELECT household_id FROM portfolio WHERE id = ?)
                ORDER BY w.id DESC LIMIT 200
                """, (rs, i) -> new WashSaleView(rs.getLong(1), rs.getObject(2, OffsetDateTime.class), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getLong(5), rs.getLong(6), rs.getLong(7),
                rs.getObject(8, LocalDate.class), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBoolean(11)),
                portfolioId);
    }

    private static String washSql(boolean permanent) {
        return """
                SELECT EXTRACT(YEAR FROM t.trade_date)::int, SUM(w.disallowed_loss)
                FROM wash_sale_event w JOIN lot_closure c ON c.id = w.loss_closure_id JOIN trade t ON t.id = c.trade_id
                JOIN portfolio p ON p.id = t.portfolio_id
                WHERE (p.household_id = ? OR p.id = ?) AND w.permanent = %s GROUP BY 1
                """.formatted(permanent);
    }

    private Map<Integer, BigDecimal> sumByYear(String sql, Object... args) {
        Map<Integer, BigDecimal> out = new HashMap<>();
        jdbc.query(sql, rs -> {
            out.put(rs.getInt(1), rs.getBigDecimal(2));
        }, args);
        return out;
    }
}
