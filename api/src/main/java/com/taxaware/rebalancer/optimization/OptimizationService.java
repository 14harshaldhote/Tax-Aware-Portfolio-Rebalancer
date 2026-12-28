package com.taxaware.rebalancer.optimization;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.ConflictException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.events.Outbox;
import com.taxaware.rebalancer.events.Streams;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ApprovalResult;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.portfolio.Portfolio;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.quant.QuantDtos.Buy;
import com.taxaware.rebalancer.quant.QuantDtos.LotSale;
import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.quant.QuantJson;
import com.taxaware.rebalancer.security.CurrentUser;
import com.taxaware.rebalancer.security.ForbiddenException;
import com.taxaware.rebalancer.servicekeys.ResultSignatures;
import com.taxaware.rebalancer.servicekeys.ServiceKeys;
import com.taxaware.rebalancer.signing.SignedRecordService;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeReason;
import com.taxaware.rebalancer.trade.TradeService;
import com.taxaware.rebalancer.washsale.WashSaleService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Proposal lifecycle: PENDING, RUNNING, then COMPLETED (or FAILED), then APPROVED or REJECTED.
 *
 * <p>Proposals are asynchronous. {@link #propose} stores a PENDING run and puts a message on the
 * optimization.requested stream; the quant worker solves it and writes the result to the run.
 * The caller gets 202 Accepted at once and polls the run. A slow solve never holds an API thread,
 * a database connection or a row lock, and adding workers adds throughput.
 *
 * <p>The stream message goes through the transactional outbox: it is stored in the same transaction
 * as the PENDING run, so a run can never exist without its message (see {@link Outbox}).
 */
@Service
public class OptimizationService {

    private static final Logger ALERT = LoggerFactory.getLogger("SECURITY_ALERT");
    private static final Logger log = LoggerFactory.getLogger(OptimizationService.class);
    static final double DEFAULT_LAMBDA = 0.05;

    private final OptimizationRunRepository runs;
    private final PortfolioRepository portfolios;
    private final QuantJson json;
    private final TradeService trades;
    private final TransactionTemplate tx;
    private final Outbox outbox;
    private final ApplicationEventPublisher events;
    private final AuditService audit;
    private final WashSaleService washSales;
    private final SignedRecordService records;
    private final ServiceKeys serviceKeys;

    public OptimizationService(OptimizationRunRepository runs, PortfolioRepository portfolios, QuantJson json,
                               TradeService trades, TransactionTemplate tx, Outbox outbox,
                               ApplicationEventPublisher events, AuditService audit,
                               WashSaleService washSales, SignedRecordService records, ServiceKeys serviceKeys) {
        this.runs = runs;
        this.portfolios = portfolios;
        this.json = json;
        this.trades = trades;
        this.tx = tx;
        this.outbox = outbox;
        this.events = events;
        this.audit = audit;
        this.washSales = washSales;
        this.records = records;
        this.serviceKeys = serviceKeys;
    }

    public RunView propose(long portfolioId, ProposeRequest request) {
        if (!portfolios.existsById(portfolioId)) {
            throw new NotFoundException("Portfolio " + portfolioId + " not found");
        }
        double lambda = request.lambdaTax() != null ? request.lambdaTax() : DEFAULT_LAMBDA;
        RunKind kind = request.kind() != null ? request.kind() : RunKind.REBALANCE;
        // Saved with the run (so a re-queue sends the same options) and sent to the worker.
        Map<String, Object> paramMap = new LinkedHashMap<>();
        paramMap.put("lambda_tax", lambda);
        paramMap.put("kappa", request.kappa());
        paramMap.put("gain_budget", request.gainBudget());
        String options = request.options() == null ? null : json.write(request.options());
        if (options != null) {
            paramMap.put("options", request.options());
        }
        String params = json.write(paramMap);

        Long maker = CurrentUser.find().map(CurrentUser::id).orElse(null);
        // The run and its message commit together (transactional outbox).
        Outbox.Event event = Objects.requireNonNull(tx.execute(s -> {
            Long id = runs.save(new OptimizationRun(portfolioId, kind, BigDecimal.valueOf(lambda), params, maker)).getId();
            audit.record("PROPOSED", "optimization_run", id, portfolioId,
                    Map.of("kind", kind.name(), "lambdaTax", BigDecimal.valueOf(lambda)));
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("run_id", id);
            message.put("portfolio_id", portfolioId);
            message.put("lambda_tax", lambda);
            message.put("kappa", request.kappa());
            message.put("gain_budget", request.gainBudget());
            if (options != null) {
                message.put("options", options);
            }
            return outbox.enqueue(Streams.OPTIMIZATION_REQUESTED, message);
        }));
        long runId = Long.parseLong(event.fields().get("run_id"));
        // Fast path. If Redis is down the run still stands: the outbox relay sends it when Redis is back.
        outbox.publishNow(event);
        log.info("Queued optimisation run {} for portfolio {} (lambda {})", runId, portfolioId, lambda);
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
     *
     * <p>Locks, always in this order (one global order means two approvals can't deadlock):
     * <ol>
     *   <li>the run row (SELECT ... FOR UPDATE): a double-click or two tabs approving the same run
     *       queue up here; the second one then sees APPROVED and is refused;</li>
     *   <li>the household's portfolio rows, in id order (a wash sale can touch a sibling account):
     *       every trade, manual or approved, takes these locks, so trades on one
     *       portfolio happen one at a time.</li>
     * </ol>
     * Holding the portfolio lock, the proposal's version is compared with the portfolio's. If anything
     * traded since the optimizer read the lots, the proposal was solved for holdings that no longer
     * exist, so it is refused (409) rather than half-applied. Any failure rolls back everything.
     */
    @Transactional
    public ApprovalResult approve(long runId) {
        OptimizationRun run = runs.findByIdForUpdate(runId)
                .orElseThrow(() -> new NotFoundException("Optimisation run " + runId + " not found"));
        if (run.getStatus() != RunStatus.COMPLETED) {
            throw new BusinessRuleException("Run " + runId + " is " + run.getStatus() + "; only COMPLETED runs can be approved");
        }
        Long checker = fourEyes(run);
        // The whole household, in id order: the trades below may adjust lots in a sibling account.
        Portfolio portfolio = washSales.lockHousehold(run.getPortfolioId());
        if (portfolio == null) {
            throw new NotFoundException("Portfolio " + run.getPortfolioId() + " not found");
        }
        if (run.getBasedOnVersion() != null && !run.getBasedOnVersion().equals(portfolio.getVersion())) {
            throw new ConflictException("Portfolio " + portfolio.getId() + " has traded since proposal " + runId
                    + " was made (version " + run.getBasedOnVersion() + ", now " + portfolio.getVersion()
                    + "). Run the optimizer again.");
        }
        // With service keys on, the trades come from the quant engine's signed result, never the stored copy.
        OptimizeResult proposal = json.read(signedResult(run), OptimizeResult.class);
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
        run.markDecided(RunStatus.APPROVED, checker);
        audit.record("APPROVED", "optimization_run", runId, run.getPortfolioId(), Map.of(
                "maker", String.valueOf(run.getCreatedBy()), "trades", tradeIds.size(),
                "basedOnVersion", String.valueOf(run.getBasedOnVersion())));
        // Who proposed, who approved and what was booked, signed together with the trades.
        records.signRunApproval(runId);
        // Stored in the outbox with the trades; published after commit (see TradeEventsRelay).
        Outbox.Event announced = outbox.enqueue(Streams.TRADES_EXECUTED, Map.of("run_id", runId,
                "portfolio_id", run.getPortfolioId(), "sells", sellsBySecurity.size(), "buys", proposal.buys().size(),
                "trade_ids", tradeIds.toString()));
        events.publishEvent(new TradesExecuted(runId, run.getPortfolioId(), sellsBySecurity.size(),
                proposal.buys().size(), tradeIds, announced));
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
        Long checker = fourEyes(run);
        run.markDecided(RunStatus.REJECTED, checker);
        audit.record("REJECTED", "optimization_run", runId, run.getPortfolioId(), Map.of("maker", String.valueOf(run.getCreatedBy())));
        return view(run);
    }

    /**
     * Maker-checker: whoever asked for a proposal may not approve or reject it. Returns the checker's id.
     * The run_four_eyes constraint in the database backs this up.
     */
    private static Long fourEyes(OptimizationRun run) {
        Long checker = CurrentUser.find().map(CurrentUser::id).orElse(null);
        if (checker != null && checker.equals(run.getCreatedBy())) {
            throw new ForbiddenException("Four-eyes rule: you proposed run " + run.getId()
                    + ", so someone else has to approve or reject it");
        }
        return checker;
    }

    private OptimizationRun run(long id) {
        return runs.findById(id).orElseThrow(() -> new NotFoundException("Optimisation run " + id + " not found"));
    }

    /**
     * The result JSON, checked against the quant engine's ML-DSA signature when service keys are on:
     * signed by the "quant" key, for this run, portfolio and portfolio version, and the same as the
     * stored jsonb. Any failure is refused with 409 and raised as a security alert.
     */
    private String signedResult(OptimizationRun run) {
        if (!serviceKeys.enabled() || run.getResult() == null) {
            return run.getResult();
        }
        ResultSignatures.Checked checked = ResultSignatures.check(serviceKeys, run.getId(), run.getPortfolioId(),
                run.getBasedOnVersion(), run.getResultSigned(), run.getResultSignature(), run.getResultKeyId());
        ResultSignatures.Failure failure = checked.failure();
        if (checked.ok() && !sameJson(checked.resultJson(), run.getResult())) {
            failure = ResultSignatures.Failure.CHANGED;
        }
        if (failure != null) {
            ALERT.error("SECURITY_ALERT RESULT_CHECK_FAILED: run={} portfolio={} reason={}", run.getId(),
                    run.getPortfolioId(), failure);
            try {
                audit.recordAlert("RESULT_CHECK_FAILED", "optimization_run", run.getId(), run.getPortfolioId(),
                        Map.of("reason", failure.name(), "keyId", String.valueOf(run.getResultKeyId())));
            } catch (RuntimeException e) {
                ALERT.error("Could not write the audit alert for run {}", run.getId(), e);
            }
            throw new ConflictException("Proposal " + run.getId() + " failed its quant engine signature check ("
                    + failure + "). The security team has been alerted.");
        }
        return checked.resultJson();
    }

    /** Equal as JSON, with numbers compared by value, since jsonb rewrites the text it stores. */
    private boolean sameJson(String a, String b) {
        try {
            return json.mapper().readTree(a).equals(NUMERIC, json.mapper().readTree(b));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            return false;
        }
    }

    private static final java.util.Comparator<com.fasterxml.jackson.databind.JsonNode> NUMERIC = (x, y) -> {
        if (x.isNumber() && y.isNumber()) {
            return x.decimalValue().compareTo(y.decimalValue());
        }
        return x.equals(y) ? 0 : 1;
    };

    private RunView view(OptimizationRun r) {
        String result = signedResult(r);
        OptimizeResult proposal = result == null ? null : json.read(result, OptimizeResult.class);
        return new RunView(r.getId(), r.getPortfolioId(), r.getKind(), r.getStatus(), r.getLambdaTax(),
                r.getCreatedAt(), r.getCompletedAt(), r.getTrackingErrorBefore(), r.getTrackingErrorAfter(),
                r.getEstTaxCost(), r.getEstTaxSaved(), r.getError(), proposal, r.getCreatedBy(), r.getDecidedBy(),
                r.getDecidedAt());
    }
}
