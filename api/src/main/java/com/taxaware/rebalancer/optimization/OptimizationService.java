package com.taxaware.rebalancer.optimization;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ApprovalResult;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.Buy;
import com.taxaware.rebalancer.quant.QuantDtos.LotSale;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeRequest;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.quant.QuantJson;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeReason;
import com.taxaware.rebalancer.trade.TradeService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proposal lifecycle: PENDING, RUNNING, then COMPLETED (or FAILED), then APPROVED or REJECTED.
 *
 * <p>The quant call is made outside any database transaction: holding a transaction open across a
 * remote call ties up a connection and row locks for as long as the solver runs.
 */
@Service
public class OptimizationService {

    private static final Logger log = LoggerFactory.getLogger(OptimizationService.class);
    static final double DEFAULT_LAMBDA = 0.05;

    private final OptimizationRunRepository runs;
    private final PortfolioRepository portfolios;
    private final QuantClient quant;
    private final QuantJson json;
    private final TradeService trades;
    private final TransactionTemplate tx;

    public OptimizationService(OptimizationRunRepository runs, PortfolioRepository portfolios, QuantClient quant,
                               QuantJson json, TradeService trades, TransactionTemplate tx) {
        this.runs = runs;
        this.portfolios = portfolios;
        this.quant = quant;
        this.json = json;
        this.trades = trades;
        this.tx = tx;
    }

    public RunView propose(long portfolioId, ProposeRequest request) {
        if (!portfolios.existsById(portfolioId)) {
            throw new NotFoundException("Portfolio " + portfolioId + " not found");
        }
        double lambda = request.lambdaTax() != null ? request.lambdaTax() : DEFAULT_LAMBDA;
        RunKind kind = request.kind() != null ? request.kind() : RunKind.REBALANCE;
        String params = "{\"lambda_tax\": %s, \"kappa\": %s, \"gain_budget\": %s}".formatted(
                lambda, request.kappa(), request.gainBudget());

        Long runId = tx.execute(s -> {
            OptimizationRun run = new OptimizationRun(portfolioId, kind, BigDecimal.valueOf(lambda), params);
            run.markRunning();
            return runs.save(run).getId();
        });
        try {
            // Synchronous for now; Day 6 moves this onto the optimization.requested stream.
            quant.optimize(new OptimizeRequest(portfolioId, null, lambda, request.kappa(), request.gainBudget(), runId));
        } catch (RuntimeException e) {
            log.warn("Optimisation run {} failed: {}", runId, e.getMessage());
            tx.executeWithoutResult(s -> runs.findById(runId).ifPresent(r -> {
                if (r.getStatus() == RunStatus.RUNNING) {
                    r.markFailed(e.getMessage());
                }
            }));
            throw e;
        }
        return get(runId);
    }

    @Transactional(readOnly = true)
    public RunView get(long runId) {
        return view(run(runId));
    }

    @Transactional(readOnly = true)
    public List<RunView> recent(long portfolioId) {
        return runs.findTop20ByPortfolioIdOrderByIdDesc(portfolioId).stream().map(this::view).toList();
    }

    /**
     * Execute a completed proposal: sells first (to raise cash), then buys, all in one transaction.
     * Every trade re-checks the wash-sale rule and lot quantities, because the data may have changed
     * since the proposal was made. Any failure rolls back the whole approval.
     */
    @Transactional
    public ApprovalResult approve(long runId) {
        OptimizationRun run = runs.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Optimisation run " + runId + " not found"));
        if (run.getStatus() != RunStatus.COMPLETED) {
            throw new BusinessRuleException("Run " + runId + " is " + run.getStatus() + "; only COMPLETED runs can be approved");
        }
        OptimizeResult proposal = json.read(run.getResult(), OptimizeResult.class);
        TradeReason reason = run.getKind() == RunKind.TRANSITION ? TradeReason.TRANSITION : TradeReason.REBALANCE;

        Map<Long, Map<Long, BigDecimal>> sellsBySecurity = new TreeMap<>();
        for (LotSale s : proposal.sells()) {
            sellsBySecurity.computeIfAbsent(s.securityId(), k -> new LinkedHashMap<>()).merge(s.lotId(), s.shares(),
                    BigDecimal::add);
        }
        List<Long> tradeIds = new ArrayList<>();
        BigDecimal cash = null;
        for (var e : sellsBySecurity.entrySet()) {
            var result = trades.sellLots(run.getPortfolioId(), e.getKey(), e.getValue(), reason, runId);
            tradeIds.add(result.tradeId());
            cash = result.cashAfter();
        }
        for (Buy b : proposal.buys()) {
            var result = trades.buy(run.getPortfolioId(), new BuyRequest(b.securityId(), b.shares(), reason), runId);
            tradeIds.add(result.tradeId());
            cash = result.cashAfter();
        }
        run.markDecided(RunStatus.APPROVED);
        log.info("Approved run {}: {} sells, {} buys", runId, sellsBySecurity.size(), proposal.buys().size());
        return new ApprovalResult(runId, run.getStatus(), sellsBySecurity.size(), proposal.buys().size(), tradeIds, cash);
    }

    @Transactional
    public RunView reject(long runId) {
        OptimizationRun run = runs.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Optimisation run " + runId + " not found"));
        if (run.getStatus() != RunStatus.COMPLETED) {
            throw new BusinessRuleException("Run " + runId + " is " + run.getStatus() + "; only COMPLETED runs can be rejected");
        }
        run.markDecided(RunStatus.REJECTED);
        return view(run);
    }

    private OptimizationRun run(long id) {
        return runs.findById(id).orElseThrow(() -> new NotFoundException("Optimisation run " + id + " not found"));
    }

    private RunView view(OptimizationRun r) {
        OptimizeResult proposal = r.getResult() == null ? null : json.read(r.getResult(), OptimizeResult.class);
        return new RunView(r.getId(), r.getPortfolioId(), r.getKind(), r.getStatus(), r.getLambdaTax(),
                r.getCreatedAt(), r.getCompletedAt(), r.getTrackingErrorBefore(), r.getTrackingErrorAfter(),
                r.getEstTaxCost(), r.getEstTaxSaved(), r.getError(), proposal);
    }
}
