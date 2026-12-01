package com.taxaware.rebalancer.optimization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ApprovalResult;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.quant.QuantDtos.TradeOptions;
import com.taxaware.rebalancer.events.OutboxRelay;
import com.taxaware.rebalancer.events.StreamPublisher;
import com.taxaware.rebalancer.events.Streams;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Transactional;

/** Approval turns a stored proposal into trades. The quant engine is mocked: only the ledger is under test. */
@Transactional
class OptimizationServiceTest extends IntegrationTestBase {

    @Autowired
    OptimizationService service;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManager em;

    @MockitoSpyBean
    StreamPublisher publisher;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    OutboxRelay relay;

    long portfolioId;
    long aapl;
    long msft;
    long lossLot;
    long gainLot;

    @BeforeEach
    void setUp() {
        aapl = id("AAPL");
        msft = id("MSFT");
        portfolioId = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash)
                SELECT u.id, 'Opt test', b.id, 100 FROM app_user u, benchmark b WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 190, 190)", aapl);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 400, 400)", msft);
        lossLot = lot(aapl, "2025-07-01", 100, "210");  // short-term loss of $20/share
        gainLot = lot(aapl, "2022-03-01", 100, "150");  // long-term gain of $40/share
    }

    @Test
    void approvingExecutesSellsThenBuysAndLinksTradesToTheRun() {
        long run = completedRun("""
                {"sells": [{"lot_id": %d, "security_id": %d, "ticker": "AAPL", "shares": 50, "price": 190,
                            "cost_basis": 210, "realized_gain": -1000, "term": "ST"}],
                 "buys": [{"security_id": %d, "ticker": "MSFT", "shares": 20, "price": 400, "amount": 8000}]}
                """.formatted(lossLot, aapl, msft));

        ApprovalResult result = service.approve(run);
        em.flush();

        assertThat(result.status()).isEqualTo(RunStatus.APPROVED);
        assertThat(result.tradeIds()).hasSize(2);
        assertThat(result.cashAfter()).isEqualByComparingTo("1600");   // 100 + 9500 - 8000
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE run_id = ?", Integer.class, run)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT reason FROM trade WHERE run_id = ? AND side = 'SELL'", String.class, run))
                .isEqualTo("HARVEST");
        assertThat(jdbc.queryForObject("SELECT open_qty FROM tax_lot WHERE id = ?", BigDecimal.class, lossLot))
                .isEqualByComparingTo("50");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM restricted_security WHERE portfolio_id = ? AND security_id = ?",
                Integer.class, portfolioId, aapl)).isEqualTo(1);
    }

    @Test
    void aRunCannotBeApprovedTwice() {
        long run = completedRun("{\"sells\": [], \"buys\": []}");
        service.approve(run);
        assertThatThrownBy(() -> service.approve(run))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("APPROVED");
    }

    @Test
    void aStaleProposalIsRejectedAsAWholeAndNothingIsTraded() {
        long run = completedRun("""
                {"sells": [{"lot_id": %d, "security_id": %d, "ticker": "AAPL", "shares": 50, "price": 190,
                            "cost_basis": 150, "realized_gain": 2000, "term": "LT"}],
                 "buys": [{"security_id": %d, "ticker": "MSFT", "shares": 1000, "price": 400, "amount": 400000}]}
                """.formatted(gainLot, aapl, msft));
        assertThatThrownBy(() -> service.approve(run))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Insufficient cash");
    }

    @Test
    void sellingMoreThanALotHoldsIsRefused() {
        long run = completedRun("""
                {"sells": [{"lot_id": %d, "security_id": %d, "ticker": "AAPL", "shares": 101, "price": 190,
                            "cost_basis": 150, "realized_gain": 4040, "term": "LT"}], "buys": []}
                """.formatted(gainLot, aapl));
        assertThatThrownBy(() -> service.approve(run))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("only");
    }

    @Test
    void proposeStoresAPendingRunAndQueuesIt() {
        var view = service.propose(portfolioId, new ProposeRequest(0.2, null, null, null));

        assertThat(view.status()).isEqualTo(RunStatus.PENDING);
        var last = redis.opsForStream().reverseRange(Streams.OPTIMIZATION_REQUESTED, Range.unbounded(),
                Limit.limit().count(1));
        assertThat(last).hasSize(1);
        assertThat(last.getFirst().getValue())
                .containsEntry("run_id", String.valueOf(view.id()))
                .containsEntry("portfolio_id", String.valueOf(portfolioId))
                .containsEntry("lambda_tax", "0.2")
                .containsEntry("kappa", "");
    }

    @Test
    void tradeOptionsTravelWithTheRunAndTheMessage() {
        var options = new TradeOptions(10.0, true, 0.02, 0.01, "factor", List.of(aapl));
        var view = service.propose(portfolioId, new ProposeRequest(0.05, null, null, null, options));

        var last = redis.opsForStream().reverseRange(Streams.OPTIMIZATION_REQUESTED, Range.unbounded(),
                Limit.limit().count(1));
        String sent = String.valueOf(last.getFirst().getValue().get("options"));
        assertThat(sent).contains("\"spread_bps\":10.0", "\"whole_shares\":true", "\"max_sector_active\":0.02",
                "\"risk_model\":\"factor\"", "\"excluded_ids\":[" + aapl + "]");
        String saved = jdbc.queryForObject("SELECT params::text FROM optimization_run WHERE id = ?", String.class,
                view.id());
        assertThat(saved).contains("\"spread_bps\": 10.0", "\"cash_target\": 0.01");
    }

    @Test
    void aQueueOutageKeepsTheRunAndItsMessageInTheOutboxUntilRedisIsBack() {
        doThrow(new RedisConnectionFailureException("down")).when(publisher).publish(any(), any());

        var view = service.propose(portfolioId, new ProposeRequest(0.05, null, null, null));

        // The caller still gets its PENDING run: the message waits in the outbox, committed with the run.
        assertThat(view.status()).isEqualTo(RunStatus.PENDING);
        em.flush();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM outbox_event WHERE published_at IS NULL AND stream = ? AND payload->>'run_id' = ?
                """, Integer.class, Streams.OPTIMIZATION_REQUESTED, String.valueOf(view.id()))).isEqualTo(1);

        doCallRealMethod().when(publisher).publish(any(), any());
        assertThat(relay.relay()).isGreaterThanOrEqualTo(1);

        var last = redis.opsForStream().reverseRange(Streams.OPTIMIZATION_REQUESTED, Range.unbounded(),
                Limit.limit().count(1));
        assertThat(last.getFirst().getValue()).containsEntry("run_id", String.valueOf(view.id()));
        assertThat(jdbc.queryForObject("SELECT published_at IS NOT NULL FROM outbox_event WHERE payload->>'run_id' = ?",
                Boolean.class, String.valueOf(view.id()))).isTrue();
    }

    @Test
    void approvalWritesTradesExecutedToTheOutboxInTheSameTransaction() {
        long run = completedRun("{\"sells\": [], \"buys\": []}");
        service.approve(run);
        em.flush();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event WHERE stream = ? AND payload->>'run_id' = ?",
                Integer.class, Streams.TRADES_EXECUTED, String.valueOf(run))).isEqualTo(1);
    }

    private long completedRun(String trades) {
        String result = """
                {"portfolio_id": %d, "as_of": "2026-01-02", "lambda_tax": 0.05, "status": "COMPLETED",
                 "message": "ok", "tracking_error_before": 0.05, "tracking_error_after": 0.02,
                 "est_tax_cost": -370, "realized_short_term": -1000, "realized_long_term": 0,
                 "harvested_losses": -1000, "turnover": 0.1, "cash_after": 1600, %s
                """.formatted(portfolioId, trades.strip().substring(1));
        return jdbc.queryForObject("""
                INSERT INTO optimization_run (portfolio_id, status, lambda_tax, result)
                VALUES (?, 'COMPLETED', 0.05, CAST(? AS jsonb)) RETURNING id
                """, Long.class, portfolioId, result);
    }

    private long lot(long securityId, String acquired, int qty, String basis) {
        return jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, ?::date, ?, ?, ?::numeric) RETURNING id
                """, Long.class, portfolioId, securityId, acquired, qty, qty, basis);
    }

    private long id(String ticker) {
        return jdbc.queryForObject("SELECT id FROM security WHERE ticker = ?", Long.class, ticker);
    }
}
