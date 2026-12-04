package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.optimization.OptimizationService;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import com.taxaware.rebalancer.quant.QuantDtos.Buy;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.security.CurrentUser;
import com.taxaware.rebalancer.security.Role.Permission;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The checks an approver runs in their head before signing off a proposal, made explicit: someone
 * other than the proposer is deciding, nothing restricted is being bought, cash stays positive, the
 * year's gains stay inside budget, tracking error falls and the prices are still the ones it was
 * solved on. Blocking checks are also enforced elsewhere (four-eyes in the approval, restrictions in
 * the optimizer); this view shows the approver why the proposal is safe.
 */
@Service
@Transactional(readOnly = true)
public class PreTradeCheckService {

    public record Check(String id, String label, boolean passed, boolean blocking, String detail) {
    }

    public record PreTrade(long runId, boolean ready, List<Check> checks) {
    }

    private final OptimizationService runs;
    private final PortfolioService portfolios;
    private final TaxYearToDateService taxYtd;
    private final NamedParameterJdbcTemplate jdbc;

    public PreTradeCheckService(OptimizationService runs, PortfolioService portfolios, TaxYearToDateService taxYtd,
                                NamedParameterJdbcTemplate jdbc) {
        this.runs = runs;
        this.portfolios = portfolios;
        this.taxYtd = taxYtd;
        this.jdbc = jdbc;
    }

    public PreTrade checks(long runId) {
        RunView run = runs.get(runId);
        OptimizeResult p = run.proposal();
        if (p == null) {
            throw new NotFoundException("Run " + runId + " has no proposal to check");
        }
        long pid = run.portfolioId();
        List<Check> checks = new ArrayList<>();
        checks.add(fourEyes(run));
        checks.add(restricted(pid, p.buys()));
        checks.add(new Check("CASH", "Cash stays positive", p.cashAfter().signum() >= 0, true,
                "Cash after trades " + money(p.cashAfter())));
        checks.add(budget(pid, p));
        boolean falls = p.trackingErrorAfter() <= p.trackingErrorBefore();
        checks.add(new Check("TRACKING", "Tracking error falls", falls, false,
                String.format(Locale.US, "%.2f%% to %.2f%%", p.trackingErrorBefore() * 100, p.trackingErrorAfter() * 100)));
        checks.add(fresh(p.asOf()));
        boolean ready = checks.stream().allMatch(c -> c.passed() || !c.blocking());
        return new PreTrade(runId, ready, checks);
    }

    private Check fourEyes(RunView run) {
        String maker = run.createdBy() == null ? "the scheduled review"
                : jdbc.queryForObject("SELECT coalesce(full_name, email) FROM app_user WHERE id = :id",
                        Map.of("id", run.createdBy()), String.class);
        CurrentUser me = CurrentUser.find().orElse(null);
        boolean other = me != null && !Long.valueOf(me.id()).equals(run.createdBy());
        boolean passed = other && me.can(Permission.APPROVE);
        String detail = "Proposed by " + maker + (passed ? "" : other ? "; you can't approve" : "; you proposed it");
        return new Check("FOUR_EYES", "A second person approves", passed, true, detail);
    }

    private Check restricted(long pid, List<Buy> buys) {
        if (buys.isEmpty()) {
            return new Check("RESTRICTED", "No restricted buys", true, true, "No buys");
        }
        List<String> hits = jdbc.queryForList("""
                SELECT s.ticker FROM security s
                WHERE s.id IN (:ids) AND (
                    EXISTS (SELECT 1 FROM restricted_security r
                            WHERE r.portfolio_id = :pid AND r.security_id = s.id AND r.until_date >= current_date)
                 OR EXISTS (SELECT 1 FROM portfolio_exclusion e WHERE e.portfolio_id = :pid AND e.security_id = s.id))
                ORDER BY s.ticker
                """, new MapSqlParameterSource("pid", pid).addValue("ids", buys.stream().map(Buy::securityId).toList()),
                String.class);
        return new Check("RESTRICTED", "No restricted buys", hits.isEmpty(), true, hits.isEmpty()
                ? buys.size() + " buys clear of wash-sale windows and exclusions"
                : "Restricted: " + String.join(", ", hits));
    }

    private Check budget(long pid, OptimizeResult p) {
        TaxYearToDateService.TaxYtd ytd = taxYtd.yearToDate(pid, portfolios.get(pid).totalValue());
        BigDecimal after = ytd.netGains().add(p.realizedShortTerm()).add(p.realizedLongTerm());
        if (ytd.gainBudget() == null) {
            return new Check("BUDGET", "Gains within the yearly budget", true, false,
                    "No budget set; net gains this year would be " + money(after));
        }
        boolean within = after.compareTo(ytd.gainBudget()) <= 0;
        return new Check("BUDGET", "Gains within the yearly budget", within, false,
                money(after.max(BigDecimal.ZERO)) + " of " + money(ytd.gainBudget()) + " after these trades");
    }

    private Check fresh(LocalDate solvedOn) {
        LocalDate latest = jdbc.getJdbcTemplate().queryForObject("SELECT max(price_date) FROM price_daily", LocalDate.class);
        boolean same = latest == null || solvedOn == null || !latest.isAfter(solvedOn);
        return new Check("PRICES", "Prices unchanged since the proposal", same, false,
                same ? "Solved on " + solvedOn + " prices" : "Solved on " + solvedOn + "; prices now run to " + latest);
    }

    private static String money(BigDecimal v) {
        NumberFormat f = NumberFormat.getCurrencyInstance(Locale.US);
        f.setMaximumFractionDigits(0);
        return f.format(v);
    }
}
