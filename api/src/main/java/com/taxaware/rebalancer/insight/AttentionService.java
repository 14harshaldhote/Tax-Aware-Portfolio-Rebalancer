package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.client.ClientService;
import com.taxaware.rebalancer.client.ClientService.Account;
import com.taxaware.rebalancer.client.ClientService.Client;
import com.taxaware.rebalancer.insight.TaxYearToDateService.TaxYtd;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * One list of what needs a person across every account the caller can see, worst first: proposals
 * waiting for sign-off, accounts drifting from the index, losses worth harvesting, gains budgets
 * nearly spent and idle cash. Each item links to the page that fixes it. If the quant engine is
 * down the list still shows what the database alone can tell.
 */
@Service
public class AttentionService {

    public enum Severity { CRITICAL, WARNING, INFO }

    public enum Kind { APPROVAL, TRACKING_ERROR, HARVEST, GAIN_BUDGET, IDLE_CASH }

    public record Item(Severity severity, Kind kind, long portfolioId, String account, long householdId,
                       String household, String title, BigDecimal amount, Double ratio, String link) {
    }

    public record Attention(List<Item> items, int accountsChecked, int accountsUnavailable) {
    }

    static final double TE_WARN = 0.015;
    static final double TE_CRITICAL = 0.03;
    static final BigDecimal HARVEST_MIN = new BigDecimal("5000");
    static final double BUDGET_WARN = 0.8;
    static final double CASH_WARN = 0.02;

    private static final Logger log = LoggerFactory.getLogger(AttentionService.class);

    private final ClientService clients;
    private final TaxYearToDateService taxYtd;
    private final QuantClient quant;
    private final JdbcTemplate jdbc;

    public AttentionService(ClientService clients, TaxYearToDateService taxYtd, QuantClient quant, JdbcTemplate jdbc) {
        this.clients = clients;
        this.taxYtd = taxYtd;
        this.quant = quant;
        this.jdbc = jdbc;
    }

    public Attention attention() {
        List<Item> items = new ArrayList<>();
        int checked = 0;
        int unavailable = 0;
        for (Client c : clients.clients()) {
            for (Account a : c.accounts()) {
                checked++;
                Ctx ctx = new Ctx(a, c);
                approvals(ctx, items);
                budget(ctx, items);
                try {
                    market(ctx, quant.rebalanceCheck(a.id()), items);
                } catch (RuntimeException e) {
                    unavailable++;
                    log.warn("Attention: rebalance check for portfolio {} failed: {}", a.id(), e.getMessage());
                }
            }
        }
        items.sort(Comparator.comparing(Item::severity)
                .thenComparing(Item::kind)
                .thenComparing(AttentionService::size, Comparator.reverseOrder()));
        return new Attention(items, checked, unavailable);
    }

    private static double size(Item i) {
        return i.amount() != null ? i.amount().doubleValue() : i.ratio() != null ? i.ratio() : 0;
    }

    private record Ctx(Account account, Client client) {
        Item item(Severity s, Kind k, String title, BigDecimal amount, Double ratio, String page) {
            return new Item(s, k, account.id(), account.name(), client.householdId(), client.name(), title, amount,
                    ratio, "/p/" + account.id() + "/" + page);
        }
    }

    private void approvals(Ctx ctx, List<Item> items) {
        jdbc.query("""
                SELECT r.id, (r.result->>'est_tax_cost')::numeric AS tax
                FROM optimization_run r
                WHERE r.portfolio_id = ? AND r.status = 'COMPLETED' ORDER BY r.id
                """, rs -> {
                    long runId = rs.getLong("id");
                    items.add(ctx.item(Severity.CRITICAL, Kind.APPROVAL, "Proposal #" + runId + " is waiting for approval",
                            rs.getBigDecimal("tax"), null, "runs/" + runId));
                }, ctx.account().id());
    }

    private void budget(Ctx ctx, List<Item> items) {
        TaxYtd ytd = taxYtd.yearToDate(ctx.account().id(), ctx.account().totalValue());
        if (ytd.budgetUsed() == null) {
            return;
        }
        double used = ytd.budgetUsed().doubleValue();
        if (used >= BUDGET_WARN) {
            String title = used > 1 ? "Gains budget exceeded" : "Gains budget nearly used";
            items.add(ctx.item(used > 1 ? Severity.CRITICAL : Severity.WARNING, Kind.GAIN_BUDGET, title,
                    ytd.netGains(), used, "overview"));
        }
    }

    private void market(Ctx ctx, RebalanceCheck check, List<Item> items) {
        if (check.trackingError() > TE_WARN) {
            items.add(ctx.item(check.trackingError() > TE_CRITICAL ? Severity.CRITICAL : Severity.WARNING,
                    Kind.TRACKING_ERROR, "Drifting from the index", null, check.trackingError(), "optimize"));
        }
        BigDecimal loss = check.harvestableLoss() == null ? BigDecimal.ZERO : check.harvestableLoss().abs();
        // Losses inside an IRA save no tax, so there is nothing to harvest there.
        if (loss.compareTo(HARVEST_MIN) >= 0 && !"IRA".equals(ctx.account().accountType())) {
            items.add(ctx.item(Severity.WARNING, Kind.HARVEST, "Losses ready to harvest", loss, null, "harvest"));
        }
        if (check.cashWeight() > CASH_WARN) {
            BigDecimal cash = ctx.account().totalValue().multiply(BigDecimal.valueOf(check.cashWeight()));
            items.add(ctx.item(Severity.INFO, Kind.IDLE_CASH, "Idle cash", cash.setScale(2, RoundingMode.HALF_EVEN),
                    check.cashWeight(), "optimize"));
        }
    }
}
