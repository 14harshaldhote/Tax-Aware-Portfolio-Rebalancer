package com.taxaware.rebalancer.ai;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.optimization.OptimizationService;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import com.taxaware.rebalancer.quant.QuantDtos.Buy;
import com.taxaware.rebalancer.quant.QuantDtos.LotSale;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.security.CurrentUser;
import com.taxaware.rebalancer.security.ForbiddenException;
import com.taxaware.rebalancer.security.Role;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Why these trades": a plain-words explanation of one proposal. An adviser drafts it (Claude or the
 * template), may edit it, and someone with approval rights signs it off. Clients see only signed-off
 * explanations, so nothing a model wrote reaches a client unread.
 */
@Service
public class ExplainService {

    static final String TASK = """
            Explain one proposed set of trades to the client in 4 to 6 sentences: what is sold and bought,
            what it does to tracking error (how far the portfolio's returns can drift from its benchmark),
            what it does to this year's tax, and what it costs to trade. estTaxCost is signed: a negative
            value lowers this year's tax. Name the main tickers. Do not promise returns.
            """;

    public enum Status { DRAFT, APPROVED }

    public record Note(long id, long runId, String text, String source, Status status, boolean edited,
                       Long createdBy, OffsetDateTime createdAt, Long approvedBy, OffsetDateTime approvedAt,
                       String heldBackReason) {
    }

    /** The latest note this person may see, and what they may do with it. */
    public record Explanation(Note note, boolean canDraft, boolean canEdit, boolean canApprove, boolean claude) {
    }

    private final OptimizationService runs;
    private final PortfolioService portfolios;
    private final AiWriter writer;
    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public ExplainService(OptimizationService runs, PortfolioService portfolios, AiWriter writer, JdbcTemplate jdbc,
            AuditService audit) {
        this.runs = runs;
        this.portfolios = portfolios;
        this.writer = writer;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Explanation view(long runId) {
        runs.get(runId);
        CurrentUser me = CurrentUser.get();
        Optional<Note> latest = latest(runId);
        Note visible = latest.filter(n -> staff(me) || n.status() == Status.APPROVED).orElse(null);
        if (visible == null && !staff(me)) {
            // a client sees the last approved one, never a draft
            visible = approved(runId).orElse(null);
        }
        boolean drafter = drafter(me);
        boolean draft = visible != null && visible.status() == Status.DRAFT;
        return new Explanation(visible, drafter, drafter && draft,
                draft && me.can(Role.Permission.APPROVE) && !visible.createdBy().equals(me.id()), writer.claudeAvailable());
    }

    @Transactional
    public Explanation draft(long runId) {
        CurrentUser me = CurrentUser.get();
        if (!drafter(me)) {
            throw new ForbiddenException("Only an adviser drafts an explanation");
        }
        RunView run = runs.get(runId);
        OptimizeResult p = run.proposal();
        if (p == null) {
            throw new BusinessRuleException("Run " + runId + " has no proposal to explain");
        }
        Map<String, Object> facts = facts(run, portfolios.get(run.portfolioId()).name());
        AiWriter.Written w = writer.write("EXPLAIN_RUN", "run:" + runId, run.portfolioId(), TASK, facts, template(run));
        jdbc.update("""
                INSERT INTO ai_note (run_id, portfolio_id, text, source, status, log_id, created_by)
                VALUES (?, ?, ?, ?, 'DRAFT', ?, ?)""", runId, run.portfolioId(), w.text(), w.source().name(), w.logId(), me.id());
        audit.record("AI_EXPLANATION_DRAFTED", "optimization_run", runId, run.portfolioId(),
                Map.of("source", w.source().name(), "logId", w.logId()));
        return view(runId);
    }

    @Transactional
    public Explanation edit(long runId, String text) {
        CurrentUser me = CurrentUser.get();
        if (!drafter(me)) {
            throw new ForbiddenException("Only an adviser edits an explanation");
        }
        Note n = latest(runId).filter(x -> x.status() == Status.DRAFT)
                .orElseThrow(() -> new BusinessRuleException("There is no draft to edit; draft one first"));
        jdbc.update("UPDATE ai_note SET text = ?, edited = true WHERE id = ?", text.strip(), n.id());
        audit.record("AI_EXPLANATION_EDITED", "optimization_run", runId, runs.get(runId).portfolioId(), Map.of("noteId", n.id()));
        return view(runId);
    }

    @Transactional
    public Explanation approve(long runId) {
        CurrentUser me = CurrentUser.get();
        Note n = latest(runId).filter(x -> x.status() == Status.DRAFT)
                .orElseThrow(() -> new BusinessRuleException("There is no draft to approve"));
        if (n.createdBy().equals(me.id())) {
            throw new ForbiddenException("Four-eyes rule: you drafted this explanation, so someone else approves it");
        }
        jdbc.update("UPDATE ai_note SET status = 'APPROVED', approved_by = ?, approved_at = now() WHERE id = ?", me.id(), n.id());
        audit.record("AI_EXPLANATION_APPROVED", "optimization_run", runId, runs.get(runId).portfolioId(),
                Map.of("noteId", n.id(), "source", n.source(), "edited", n.edited()));
        return view(runId);
    }

    static boolean staff(CurrentUser me) {
        return me.admin() || me.roles().contains(Role.ADVISOR) || me.roles().contains(Role.APPROVER);
    }

    static boolean drafter(CurrentUser me) {
        return me.admin() || me.roles().contains(Role.ADVISOR);
    }

    private Optional<Note> latest(long runId) {
        return note("WHERE n.run_id = ? ORDER BY n.id DESC LIMIT 1", runId);
    }

    private Optional<Note> approved(long runId) {
        return note("WHERE n.run_id = ? AND n.status = 'APPROVED' ORDER BY n.id DESC LIMIT 1", runId);
    }

    private Optional<Note> note(String where, long runId) {
        return jdbc.query("""
                SELECT n.id, n.run_id, n.text, n.source, n.status, n.edited, n.created_by, n.created_at,
                       n.approved_by, n.approved_at, l.note
                FROM ai_note n LEFT JOIN ai_log l ON l.id = n.log_id
                """ + where, (rs, i) -> new Note(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                Status.valueOf(rs.getString(5)), rs.getBoolean(6), rs.getLong(7), rs.getObject(8, OffsetDateTime.class),
                (Long) rs.getObject(9), rs.getObject(10, OffsetDateTime.class), rs.getString(11)), runId).stream().findFirst();
    }

    /** What Claude is told, and the only numbers it may use. Sales are grouped by ticker and term. */
    static Map<String, Object> facts(RunView run, String portfolioName) {
        OptimizeResult p = run.proposal();
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("portfolio", portfolioName);
        f.put("runId", run.id());
        f.put("status", run.status());
        f.put("trackingErrorBefore", p.trackingErrorBefore());
        f.put("trackingErrorAfter", p.trackingErrorAfter());
        f.put("estTaxCost", p.estTaxCost());
        f.put("realizedShortTerm", p.realizedShortTerm());
        f.put("realizedLongTerm", p.realizedLongTerm());
        f.put("harvestedLosses", p.harvestedLosses());
        f.put("turnover", p.turnover());
        f.put("estTradingCost", p.estTradingCost());
        f.put("cashAfter", p.cashAfter());
        f.put("numberOfSales", sells(p).size());
        f.put("numberOfBuys", buys(p).size());
        f.put("sells", sells(p));
        f.put("buys", buys(p));
        return f;
    }

    static List<Map<String, Object>> sells(OptimizeResult p) {
        Map<String, Map<String, Object>> by = new LinkedHashMap<>();
        for (LotSale s : p.sells() == null ? List.<LotSale>of() : p.sells()) {
            Map<String, Object> row = by.computeIfAbsent(s.ticker() + "|" + s.term(), k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("ticker", s.ticker());
                m.put("term", "ST".equals(s.term()) ? "short-term" : "long-term");
                m.put("shares", BigDecimal.ZERO);
                m.put("realizedGain", BigDecimal.ZERO);
                return m;
            });
            row.put("shares", ((BigDecimal) row.get("shares")).add(nz(s.shares())));
            row.put("realizedGain", ((BigDecimal) row.get("realizedGain")).add(nz(s.realizedGain())));
        }
        return new ArrayList<>(by.values());
    }

    static List<Map<String, Object>> buys(OptimizeResult p) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Buy b : p.buys() == null ? List.<Buy>of() : p.buys()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("ticker", b.ticker());
            m.put("shares", b.shares());
            m.put("amount", b.amount());
            out.add(m);
        }
        return out;
    }

    static String template(RunView run) {
        OptimizeResult p = run.proposal();
        List<Map<String, Object>> sells = sells(p);
        List<Map<String, Object>> buys = buys(p);
        StringBuilder t = new StringBuilder();
        long sold = sells.stream().map(r -> r.get("ticker")).distinct().count();
        if (sold == 0) {
            t.append("This proposal sells nothing");
        } else {
            t.append("This proposal sells from ").append(sold).append(sold == 1 ? " holding (" : " holdings (")
                    .append(tickers(sells)).append(')');
        }
        if (buys.isEmpty()) {
            t.append(" and buys nothing");
        } else {
            t.append(" and buys ").append(buys.size()).append(" (").append(tickers(buys)).append(')');
        }
        t.append(". It moves tracking error, how far the portfolio's returns can drift from its benchmark, from ")
                .append(pct(p.trackingErrorBefore())).append(" to ").append(pct(p.trackingErrorAfter())).append(". ");
        BigDecimal tax = nz(p.estTaxCost());
        if (tax.signum() < 0) {
            t.append("It lowers this year's estimated tax by about ").append(money(tax.abs())).append(". ");
        } else if (tax.signum() > 0) {
            t.append("It adds about ").append(money(tax)).append(" of estimated tax this year. ");
        } else {
            t.append("It has no estimated tax effect this year. ");
        }
        if (nz(p.harvestedLosses()).signum() != 0) {
            t.append("It books ").append(money(nz(p.harvestedLosses()).abs()))
                    .append(" of losses, which can offset gains. ");
        }
        t.append("Trading costs are estimated at ").append(money(nz(p.estTradingCost()))).append('.');
        return t.toString();
    }

    private static String tickers(List<Map<String, Object>> rows) {
        List<String> names = rows.stream().map(r -> (String) r.get("ticker")).distinct().toList();
        String head = String.join(", ", names.subList(0, Math.min(5, names.size())));
        return names.size() > 5 ? head + " and " + (names.size() - 5) + " more" : head;
    }

    static String pct(double fraction) {
        return BigDecimal.valueOf(fraction * 100).setScale(1, RoundingMode.HALF_UP).toPlainString() + "%";
    }

    static String money(BigDecimal v) {
        return "$" + String.format("%,d", v.setScale(0, RoundingMode.HALF_UP).longValueExact());
    }

    private static BigDecimal nz(BigDecimal b) {
        return b == null ? BigDecimal.ZERO : b;
    }
}
