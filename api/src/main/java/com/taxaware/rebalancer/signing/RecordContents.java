package com.taxaware.rebalancer.signing;

import com.taxaware.rebalancer.tax.TaxSummaryService;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxSummary;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxYear;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads what a record is about from the database, the same way when a record is signed and when it
 * is checked later. If the rows changed in between (an amount edited in Postgres, an approver
 * swapped), the two readings differ and the check fails even though the signature itself is fine.
 *
 * <p>Only facts that never change legitimately are included. A sale's wash-sale deferral
 * ({@code disallowed_loss}) can grow when a later purchase matches it, and a lot's basis can be
 * adjusted, so those are left out of the trade record; the yearly tax statement covers the result.
 */
@Component
public class RecordContents {

    private final JdbcTemplate jdbc;
    private final TaxSummaryService taxes;

    public RecordContents(JdbcTemplate jdbc, TaxSummaryService taxes) {
        this.jdbc = jdbc;
        this.taxes = taxes;
    }

    public static String tradeSubject(long tradeId) {
        return "trade:" + tradeId;
    }

    public static String runSubject(long runId) {
        return "run:" + runId;
    }

    public static String auditSubject(long lastEventId) {
        return "audit:" + lastEventId;
    }

    /** One trade and the lot slices it closed; null if the trade doesn't exist. */
    public Map<String, Object> trade(long tradeId) {
        List<Map<String, Object>> rows = jdbc.query("""
                SELECT t.id, t.portfolio_id, t.security_id, s.ticker, t.side, t.quantity, t.price, t.trade_date,
                       t.reason, t.run_id, t.executed_by
                FROM trade t JOIN security s ON s.id = t.security_id WHERE t.id = ?
                """, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("tradeId", rs.getLong(1));
            m.put("portfolioId", rs.getLong(2));
            m.put("securityId", rs.getLong(3));
            m.put("ticker", rs.getString(4));
            m.put("side", rs.getString(5));
            m.put("quantity", rs.getBigDecimal(6));
            m.put("price", rs.getBigDecimal(7));
            m.put("tradeDate", rs.getObject(8, java.time.LocalDate.class));
            m.put("reason", rs.getString(9));
            m.put("runId", rs.getObject(10));
            m.put("executedBy", rs.getObject(11));
            return m;
        }, tradeId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> trade = rows.getFirst();
        trade.put("lotsClosed", jdbc.query("""
                SELECT lot_id, quantity, cost_basis_per_share, proceeds_per_share, realized_gain, term
                FROM lot_closure WHERE trade_id = ? ORDER BY id
                """, (rs, i) -> {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("lotId", rs.getLong(1));
            c.put("quantity", rs.getBigDecimal(2));
            c.put("costBasisPerShare", rs.getBigDecimal(3));
            c.put("proceedsPerShare", rs.getBigDecimal(4));
            c.put("realizedGain", rs.getBigDecimal(5));
            c.put("term", rs.getString(6));
            return c;
        }, tradeId));
        return trade;
    }

    /** A decided proposal: maker, checker, decision and the trades it booked; null if missing. */
    public Map<String, Object> runApproval(long runId) {
        List<Map<String, Object>> rows = jdbc.query("""
                SELECT id, portfolio_id, kind, status, lambda_tax, created_by, decided_by, decided_at,
                       based_on_version, tracking_error_before, tracking_error_after, est_tax_cost, est_tax_saved
                FROM optimization_run WHERE id = ?
                """, (rs, i) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("runId", rs.getLong(1));
            m.put("portfolioId", rs.getLong(2));
            m.put("kind", rs.getString(3));
            m.put("status", rs.getString(4));
            m.put("lambdaTax", rs.getBigDecimal(5));
            m.put("proposedBy", rs.getObject(6));
            m.put("approvedBy", rs.getObject(7));
            m.put("decidedAt", rs.getObject(8, java.time.OffsetDateTime.class));
            m.put("basedOnVersion", rs.getObject(9));
            m.put("trackingErrorBefore", rs.getBigDecimal(10));
            m.put("trackingErrorAfter", rs.getBigDecimal(11));
            m.put("estTaxCost", rs.getBigDecimal(12));
            m.put("estTaxSaved", rs.getBigDecimal(13));
            return m;
        }, runId);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> run = rows.getFirst();
        run.put("tradeIds", jdbc.queryForList("SELECT id FROM trade WHERE run_id = ? ORDER BY id", Long.class, runId));
        return run;
    }

    /** The subject of a tax statement: the household if the account has one, else the account. */
    public String taxSubject(long portfolioId, int year) {
        Long household = jdbc.queryForObject("SELECT household_id FROM portfolio WHERE id = ?", Long.class, portfolioId);
        return household != null ? "tax:household:" + household + ":" + year : "tax:portfolio:" + portfolioId + ":" + year;
    }

    /** The household's figures for one tax year, recomputed from the lot ledger. */
    public Map<String, Object> taxStatement(long portfolioId, int year) {
        TaxSummary summary = taxes.summary(portfolioId);
        TaxYear y = summary.years().stream().filter(t -> t.year() == year).findFirst().orElse(null);
        Map<String, Object> m = new LinkedHashMap<>();
        // Only the ledger's figures. No names, account list, tax rates or estimated tax: renaming an account,
        // opening a new one or updating a rate must not invalidate last year's statement.
        if (summary.householdId() != null) {
            m.put("householdId", summary.householdId());
        } else {
            m.put("portfolioId", portfolioId);
        }
        m.put("year", year);
        BigDecimal zero = BigDecimal.ZERO;
        m.put("shortTerm", y == null ? zero : y.shortTerm());
        m.put("longTerm", y == null ? zero : y.longTerm());
        m.put("carryInShortTerm", y == null ? zero : y.carryInShortTerm());
        m.put("carryInLongTerm", y == null ? zero : y.carryInLongTerm());
        m.put("netShortTerm", y == null ? zero : y.netShortTerm());
        m.put("netLongTerm", y == null ? zero : y.netLongTerm());
        m.put("ordinaryIncomeOffset", y == null ? zero : y.ordinaryIncomeOffset());
        m.put("carryForwardShortTerm", y == null ? zero : y.carryForwardShortTerm());
        m.put("carryForwardLongTerm", y == null ? zero : y.carryForwardLongTerm());
        m.put("dividends", y == null ? zero : y.dividends());
        m.put("washSaleDeferred", y == null ? zero : y.washSaleDeferred());
        m.put("washSaleLostInIra", y == null ? zero : y.washSaleLostInIra());
        return m;
    }

    /** The audit chain up to one event: that event's hash and how many events lead to it. */
    public Map<String, Object> auditCheckpoint(long lastEventId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("lastEventId", lastEventId);
        m.put("lastHash", jdbc.query("SELECT hash FROM audit_event WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, lastEventId));
        m.put("eventCount", jdbc.queryForObject("SELECT COUNT(*) FROM audit_event WHERE id <= ?", Long.class, lastEventId));
        return m;
    }
}
