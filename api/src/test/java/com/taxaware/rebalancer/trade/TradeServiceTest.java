package com.taxaware.rebalancer.trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.lot.TaxTerm;
import com.taxaware.rebalancer.portfolio.LotMethod;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeDtos.SellPreview;
import com.taxaware.rebalancer.trade.TradeDtos.SellRequest;
import com.taxaware.rebalancer.trade.TradeDtos.SellResult;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sells against a real Postgres. Each test runs in a transaction that is rolled back, so tests
 * do not see each other's data.
 */
@Transactional
class TradeServiceTest extends IntegrationTestBase {

    @Autowired
    TradeService trades;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MockMvc mvc;

    @Autowired
    EntityManager em;

    long portfolioId;
    long aapl;

    @BeforeEach
    void setUp() {
        aapl = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'AAPL'", Long.class);
        // Its own household, so wash-sale matching can't see lots other tests left behind.
        long household = jdbc.queryForObject("INSERT INTO household (name) VALUES ('trade test') RETURNING id", Long.class);
        portfolioId = jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash, lot_method, household_id)
                SELECT u.id, 'Test', b.id, 0, 'HIFO', ? FROM app_user u, benchmark b
                WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class, household);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 190, 190)", aapl);
        lot("2022-03-01", "150"); // long-term, +$40/share
        lot("2024-01-02", "185"); // long-term, +$5/share
        lot("2025-07-01", "210"); // short-term, -$20/share
    }

    @Test
    void previewShowsFifoRealisesAGainAndHifoALoss() {
        SellPreview preview = trades.previewSell(portfolioId, aapl, new BigDecimal("100"));

        var fifo = preview.outcomes().stream().filter(o -> o.method().equals("FIFO")).findFirst().orElseThrow();
        var hifo = preview.outcomes().stream().filter(o -> o.method().equals("HIFO")).findFirst().orElseThrow();
        assertThat(fifo.realizedLongTerm()).isEqualByComparingTo("4000");
        assertThat(fifo.estimatedTax()).isEqualByComparingTo("800");      // 4000 x 20%
        assertThat(hifo.realizedShortTerm()).isEqualByComparingTo("-2000");
        assertThat(hifo.estimatedTax()).isEqualByComparingTo("-740");     // -2000 x 37%: tax saved
        assertThat(openQtySum()).isEqualByComparingTo("300");             // preview changes nothing
    }

    @Test
    void sellAcrossTwoLotsWritesClosuresUpdatesLotsAndCreditsCash() {
        SellResult result = trades.sell(portfolioId,
                new SellRequest(aapl, new BigDecimal("150"), null, TradeReason.HARVEST));
        em.flush(); // push JPA changes to the database so the SQL checks below can see them

        assertThat(result.outcome().method()).isEqualTo("HIFO");
        assertThat(result.outcome().realizedShortTerm()).isEqualByComparingTo("-2000");
        assertThat(result.outcome().realizedLongTerm()).isEqualByComparingTo("250");
        assertThat(result.cashAfter()).isEqualByComparingTo("28500");

        var closures = jdbc.queryForList(
                "SELECT quantity, realized_gain, term FROM lot_closure WHERE trade_id = ? ORDER BY id",
                result.tradeId());
        assertThat(closures).hasSize(2);
        assertThat(closures.get(0).get("term")).isEqualTo(TaxTerm.ST.name());
        assertThat((BigDecimal) closures.get(1).get("quantity")).isEqualByComparingTo("50");

        Map<String, Object> closed = jdbc.queryForMap(
                "SELECT open_qty, closed_on FROM tax_lot WHERE portfolio_id = ? AND cost_basis_per_share = 210",
                portfolioId);
        assertThat((BigDecimal) closed.get("open_qty")).isEqualByComparingTo("0");
        assertThat(closed.get("closed_on")).isNotNull();
        assertThat(openQtySum()).isEqualByComparingTo("150");
    }

    @Test
    void methodCanBeOverriddenPerSale() {
        SellResult result = trades.sell(portfolioId,
                new SellRequest(aapl, new BigDecimal("100"), LotMethod.FIFO, null));
        assertThat(result.outcome().realizedLongTerm()).isEqualByComparingTo("4000");
    }

    @Test
    void overSellingIsRejectedAndChangesNothing() {
        assertThatThrownBy(() -> trades.sell(portfolioId, new SellRequest(aapl, new BigDecimal("301"), null, null)))
                .isInstanceOf(BusinessRuleException.class);
        assertThat(openQtySum()).isEqualByComparingTo("300");
    }

    @Test
    void buyNeedsEnoughCashAndCreatesALot() {
        assertThatThrownBy(() -> trades.buy(portfolioId, new BuyRequest(aapl, BigDecimal.ONE, null)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Insufficient cash");

        // FIFO sells the $150 lot at a gain, so no wash-sale restriction is created. +1900 cash.
        trades.sell(portfolioId, new SellRequest(aapl, new BigDecimal("10"), LotMethod.FIFO, null));
        var bought = trades.buy(portfolioId, new BuyRequest(aapl, new BigDecimal("5"), TradeReason.REPLACE));
        assertThat(bought.cost()).isEqualByComparingTo("950");
        assertThat(bought.cashAfter()).isEqualByComparingTo("950");
        assertThat(openQtySum()).isEqualByComparingTo("295");
    }

    @Test
    void endpointsReturnHoldingsLotsAndProblemDetails() throws Exception {
        mvc.perform(get("/api/v1/portfolios/{id}/holdings", portfolioId).with(demoUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].ticker").value("AAPL"))
                .andExpect(jsonPath("$[0].quantity").value(300));
        mvc.perform(get("/api/v1/portfolios/{id}/lots", portfolioId).with(demoUser()))
                .andExpect(jsonPath("$.length()").value(3));
        mvc.perform(post("/api/v1/portfolios/{id}/trades/sell", portfolioId).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"securityId\": " + aapl + ", \"quantity\": 1000}"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.title").value("Business rule violated"));
        mvc.perform(post("/api/v1/portfolios/{id}/trades/sell", portfolioId).with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"securityId\": " + aapl + ", \"quantity\": -5}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/portfolios/999999").with(demoUser()))
                .andExpect(status().isNotFound());
    }

    private void lot(String acquired, String basis) {
        jdbc.update("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, ?::date, 100, 100, ?::numeric)
                """, portfolioId, aapl, acquired, basis);
    }

    private BigDecimal openQtySum() {
        return jdbc.queryForObject("SELECT SUM(open_qty) FROM tax_lot WHERE portfolio_id = ?", BigDecimal.class,
                portfolioId);
    }

    @Test
    void aLossSaleRestrictsBuyingTheSameSecurityFor30DaysUnderTheBlockPolicy() {
        jdbc.update("UPDATE portfolio SET wash_sale_policy = 'BLOCK' WHERE id = ?", portfolioId);
        trades.sell(portfolioId, new SellRequest(aapl, new BigDecimal("100"), LotMethod.HIFO, TradeReason.HARVEST));
        em.flush();
        assertThat(jdbc.queryForObject(
                "SELECT until_date FROM restricted_security WHERE portfolio_id = ? AND security_id = ?",
                java.time.LocalDate.class, portfolioId, aapl)).isEqualTo("2026-02-01");

        assertThatThrownBy(() -> trades.buy(portfolioId, new BuyRequest(aapl, BigDecimal.ONE, TradeReason.REPLACE)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Wash-sale restriction");
    }

    @Test
    void aGainSaleDoesNotRestrict() {
        trades.sell(portfolioId, new SellRequest(aapl, new BigDecimal("100"), LotMethod.FIFO, null));
        em.flush();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM restricted_security WHERE portfolio_id = ?",
                Integer.class, portfolioId)).isZero();
    }

    @Test
    void harvestIsRefusedWhenTheSecurityWasBoughtInTheLast30DaysUnderTheBlockPolicy() {
        jdbc.update("UPDATE portfolio SET wash_sale_policy = 'BLOCK' WHERE id = ?", portfolioId);
        jdbc.update("""
                INSERT INTO trade (portfolio_id, security_id, side, quantity, price, trade_date, reason)
                VALUES (?, ?, 'BUY', 1, 200, DATE '2025-12-20', 'MANUAL')
                """, portfolioId, aapl);
        assertThatThrownBy(() -> trades.sell(portfolioId,
                new SellRequest(aapl, new BigDecimal("100"), LotMethod.HIFO, TradeReason.HARVEST)))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Wash sale");
    }

    @Test
    void harvestingOneShareClassRestrictsItsTwin() {
        long googl = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'GOOGL'", Long.class);
        long goog = jdbc.queryForObject("SELECT id FROM security WHERE ticker = 'GOOG'", Long.class);
        jdbc.update("INSERT INTO price_daily VALUES (?, DATE '2026-01-02', 80, 80)", googl);
        jdbc.update("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, DATE '2025-06-02', 10, 10, 100)
                """, portfolioId, googl);
        trades.sell(portfolioId, new SellRequest(googl, new BigDecimal("10"), null, TradeReason.HARVEST));
        em.flush();
        assertThat(jdbc.queryForList("SELECT security_id FROM restricted_security WHERE portfolio_id = ?",
                Long.class, portfolioId)).containsExactlyInAnyOrder(googl, goog);
    }
}
