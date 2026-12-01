package com.taxaware.rebalancer.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.taxaware.rebalancer.IntegrationTestBase;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.corporate.CorporateActionService;
import com.taxaware.rebalancer.corporate.CorporateActionService.Kind;
import com.taxaware.rebalancer.corporate.CorporateActionService.Request;
import com.taxaware.rebalancer.security.Role;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeDtos.SellRequest;
import com.taxaware.rebalancer.trade.TradeReason;
import com.taxaware.rebalancer.trade.TradeService;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** Wash-sale basis adjustment across a household, netting and carryforward, and corporate actions. */
@Transactional
class TaxLogicTests extends IntegrationTestBase {

    static final LocalDate TODAY = LocalDate.parse("2026-01-02");   // the latest price date below

    @Autowired
    TradeService trades;

    @Autowired
    TaxSummaryService taxes;

    @Autowired
    CorporateActionService actions;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    EntityManager em;

    @Autowired
    MockMvc mvc;

    long household;
    long taxable;
    long xom;
    long cvx;
    long cop;

    @BeforeEach
    void setUp() {
        xom = security("XOM");
        cvx = security("CVX");
        cop = security("COP");
        for (long s : new long[]{xom, cvx, cop}) {
            jdbc.update("INSERT INTO price_daily VALUES (?, ?, 100, 100) ON CONFLICT DO NOTHING", s, TODAY);
        }
        household = jdbc.queryForObject("INSERT INTO household (name) VALUES ('tax test') RETURNING id", Long.class);
        taxable = portfolio("Taxable", "TAXABLE");
    }

    // ------------------------------------------------------------------ wash sales

    @Test
    void aLossWashedByARecentPurchaseInASiblingAccountMovesIntoItsBasis() {
        long sibling = portfolio("Joint", "TAXABLE");
        lot(taxable, xom, "2024-01-02", "100", "150");               // long-term, -$50/share at 100
        long replacement = lot(sibling, xom, "2025-12-20", "40", "105"); // bought 13 days before the sale
        long siblingVersion = version(sibling);

        var sale = trades.sell(taxable, new SellRequest(xom, new BigDecimal("100"), null, TradeReason.HARVEST));
        em.flush();

        // 40 of the 100 loss shares are washed: $2,000 of the $5,000 loss is deferred, not lost.
        assertThat(sale.outcome().realizedLongTerm()).isEqualByComparingTo("-5000");
        assertThat(sale.disallowedLoss()).isEqualByComparingTo("2000");
        assertThat(sale.washSaleMatches()).isEqualTo(1);
        Map<String, Object> lot = jdbc.queryForMap(
                "SELECT cost_basis_per_share, holding_since, wash_matched_qty FROM tax_lot WHERE id = ?", replacement);
        assertThat((BigDecimal) lot.get("cost_basis_per_share")).isEqualByComparingTo("155");   // 105 + 50
        // Holding period tacked: the sold shares were held 731 days, so the replacement counts from 731 days before its purchase.
        assertThat(lot.get("holding_since").toString()).isEqualTo("2023-12-20");
        assertThat((BigDecimal) lot.get("wash_matched_qty")).isEqualByComparingTo("40");
        assertThat(version(sibling)).isGreaterThan(siblingVersion);   // its proposals are now stale
    }

    @Test
    void aPurchaseAfterALossSaleWashesItAndOnlyTheReplacementSharesAreAdjusted() {
        lot(taxable, xom, "2025-06-02", "10", "120");                 // short-term, -$20/share
        trades.sell(taxable, new SellRequest(xom, BigDecimal.TEN, null, TradeReason.HARVEST));

        var buy = trades.buy(taxable, new BuyRequest(xom, new BigDecimal("25"), TradeReason.MANUAL));
        em.flush();

        assertThat(buy.washSaleMatches()).isEqualTo(1);
        // The 25-share purchase is split: 10 replacement shares carry the $200, the other 15 are untouched.
        var lots = jdbc.queryForList("""
                SELECT quantity, cost_basis_per_share, holding_since FROM tax_lot
                WHERE portfolio_id = ? AND security_id = ? AND open_qty > 0 ORDER BY quantity
                """, taxable, xom);
        assertThat(lots).hasSize(2);
        assertThat((BigDecimal) lots.get(0).get("quantity")).isEqualByComparingTo("10");
        assertThat((BigDecimal) lots.get(0).get("cost_basis_per_share")).isEqualByComparingTo("120");
        assertThat(lots.get(0).get("holding_since").toString()).isEqualTo("2025-06-02");  // 214 days tacked on
        assertThat((BigDecimal) lots.get(1).get("cost_basis_per_share")).isEqualByComparingTo("100");
        assertThat(jdbc.queryForObject("""
                SELECT SUM(c.disallowed_loss) FROM lot_closure c JOIN trade t ON t.id = c.trade_id WHERE t.portfolio_id = ?
                """, BigDecimal.class, taxable)).isEqualByComparingTo("200");

        // A second purchase finds nothing left to wash.
        assertThat(trades.buy(taxable, new BuyRequest(xom, BigDecimal.ONE, TradeReason.MANUAL)).washSaleMatches()).isZero();
    }

    @Test
    void aReplacementInAnIraLosesTheLossForGood() {
        long ira = portfolio("IRA", "IRA");
        jdbc.update("UPDATE portfolio SET cash = 10000 WHERE id = ?", ira);
        lot(taxable, xom, "2025-06-02", "10", "120");
        trades.sell(taxable, new SellRequest(xom, BigDecimal.TEN, null, TradeReason.HARVEST));
        var buy = trades.buy(ira, new BuyRequest(xom, BigDecimal.TEN, TradeReason.MANUAL));
        em.flush();

        assertThat(buy.washSaleMatches()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT cost_basis_per_share FROM tax_lot WHERE id = ?", BigDecimal.class,
                buy.lotId())).isEqualByComparingTo("100");   // nothing to carry it into
        assertThat(jdbc.queryForObject("SELECT permanent FROM wash_sale_event WHERE replacement_lot_id = ?",
                Boolean.class, buy.lotId())).isTrue();
        var year = taxes.summary(taxable).years().getLast();
        assertThat(year.washSaleLostInIra()).isEqualByComparingTo("200");
        assertThat(year.shortTerm()).isEqualByComparingTo("0");   // the $200 loss never reaches Schedule D
    }

    @Test
    void theBlockPolicyStillRefusesInsteadOfAdjusting() {
        jdbc.update("UPDATE portfolio SET wash_sale_policy = 'BLOCK' WHERE id = ?", taxable);
        lot(taxable, xom, "2025-06-02", "10", "120");
        trades.sell(taxable, new SellRequest(xom, BigDecimal.TEN, null, TradeReason.HARVEST));
        assertThatThrownBy(() -> trades.buy(taxable, new BuyRequest(xom, BigDecimal.ONE, TradeReason.MANUAL)))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("Wash-sale restriction");
    }

    // ------------------------------------------------------------------ netting and carryforward

    @Test
    void aNetLossOffsetsThreeThousandOfIncomeAndCarriesTheRest() throws Exception {
        lot(taxable, xom, "2024-01-02", "100", "150");               // sells for a $5,000 long-term loss
        trades.sell(taxable, new SellRequest(xom, new BigDecimal("100"), null, TradeReason.HARVEST));
        em.flush();

        mvc.perform(get("/api/v1/portfolios/{id}/tax-summary", taxable).with(demoUser()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.years[-1].year").value(2026))
                .andExpect(jsonPath("$.years[-1].netLongTerm").value(-5000.0))
                .andExpect(jsonPath("$.years[-1].ordinaryIncomeOffset").value(3000.0))
                .andExpect(jsonPath("$.years[-1].carryForwardLongTerm").value(-2000.0))
                .andExpect(jsonPath("$.years[-1].estimatedTax").value(-1110.0));   // 3,000 x 37% saved
    }

    // ------------------------------------------------------------------ corporate actions

    @Test
    void aSplitMultipliesSharesAndDividesBasisAndCannotBeAppliedTwice() {
        long held = lot(taxable, xom, "2025-06-02", "10", "120");
        long boughtOnExDate = lot(taxable, xom, TODAY.toString(), "5", "100");

        var result = actions.apply(new Request(xom, Kind.SPLIT, TODAY, new BigDecimal("4"), null, null, null));
        em.flush();

        assertThat(result.portfolios()).extracting(CorporateActionService.Applied::portfolioId).containsExactly(taxable);
        Map<String, Object> lot = jdbc.queryForMap("SELECT open_qty, cost_basis_per_share, holding_since FROM tax_lot WHERE id = ?", held);
        assertThat((BigDecimal) lot.get("open_qty")).isEqualByComparingTo("40");
        assertThat((BigDecimal) lot.get("cost_basis_per_share")).isEqualByComparingTo("30");
        assertThat(lot.get("holding_since").toString()).isEqualTo("2025-06-02");
        assertThat(jdbc.queryForObject("SELECT open_qty FROM tax_lot WHERE id = ?", BigDecimal.class, boughtOnExDate))
                .isEqualByComparingTo("5");   // already post-split

        assertThatThrownBy(() -> actions.apply(new Request(xom, Kind.SPLIT, TODAY, new BigDecimal("4"), null, null, null)))
                .isInstanceOf(BusinessRuleException.class).hasMessageContaining("already been applied");
    }

    @Test
    void aCashDividendIsCreditedAndCountedAsIncome() {
        lot(taxable, xom, "2025-06-02", "40", "120");
        BigDecimal cashBefore = cash(taxable);

        actions.apply(new Request(xom, Kind.CASH_DIVIDEND, TODAY, null, new BigDecimal("0.5"), null, null));
        em.flush();

        assertThat(cash(taxable).subtract(cashBefore)).isEqualByComparingTo("20");
        assertThat(taxes.summary(taxable).years().getLast().dividends()).isEqualByComparingTo("20");
    }

    @Test
    void aStockMergerCarriesBasisAndHoldingPeriodIntoTheNewShares() {
        long old = lot(taxable, xom, "2023-03-01", "10", "120");
        actions.apply(new Request(xom, Kind.STOCK_MERGER, TODAY, new BigDecimal("0.5"), null, cvx, null));
        em.flush();

        assertThat(jdbc.queryForObject("SELECT open_qty FROM tax_lot WHERE id = ?", BigDecimal.class, old)).isZero();
        Map<String, Object> lot = jdbc.queryForMap("""
                SELECT quantity, cost_basis_per_share, holding_since FROM tax_lot WHERE portfolio_id = ? AND security_id = ?
                """, taxable, cvx);
        assertThat((BigDecimal) lot.get("quantity")).isEqualByComparingTo("5");
        assertThat((BigDecimal) lot.get("cost_basis_per_share")).isEqualByComparingTo("240");   // same $1,200 total
        assertThat(lot.get("holding_since").toString()).isEqualTo("2023-03-01");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trade WHERE portfolio_id = ?", Integer.class, taxable))
                .isZero();   // an exchange, not a sale: nothing realised
    }

    @Test
    void aSpinOffMovesTheIssuersBasisShareToTheNewCompany() {
        long parent = lot(taxable, xom, "2023-03-01", "10", "120");
        actions.apply(new Request(xom, Kind.SPINOFF, TODAY, new BigDecimal("0.2"), null, cop, new BigDecimal("0.25")));
        em.flush();

        assertThat(jdbc.queryForObject("SELECT cost_basis_per_share FROM tax_lot WHERE id = ?", BigDecimal.class, parent))
                .isEqualByComparingTo("90");    // keeps 75% of $1,200
        Map<String, Object> child = jdbc.queryForMap("""
                SELECT quantity, cost_basis_per_share FROM tax_lot WHERE portfolio_id = ? AND security_id = ?
                """, taxable, cop);
        assertThat((BigDecimal) child.get("quantity")).isEqualByComparingTo("2");
        assertThat((BigDecimal) child.get("cost_basis_per_share")).isEqualByComparingTo("150");   // 25% of $1,200 over 2 shares
    }

    @Test
    void onlyAnAdminCanRecordACorporateAction() throws Exception {
        String body = "{\"securityId\": %d, \"kind\": \"SPLIT\", \"exDate\": \"2026-01-02\", \"ratio\": 2}".formatted(xom);
        mvc.perform(post("/api/v1/admin/corporate-actions").with(demoUser())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        long admin = jdbc.queryForObject("SELECT id FROM app_user WHERE email = 'admin@rebalancer.local'", Long.class);
        mvc.perform(post("/api/v1/admin/corporate-actions").with(asUser(admin, Role.ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.kind").value("SPLIT"));
    }

    // ------------------------------------------------------------------ helpers

    private long security(String ticker) {
        return jdbc.queryForObject("SELECT id FROM security WHERE ticker = ?", Long.class, ticker);
    }

    private long portfolio(String name, String accountType) {
        return jdbc.queryForObject("""
                INSERT INTO portfolio (owner_id, name, benchmark_id, cash, household_id, account_type)
                SELECT u.id, ?, b.id, 100000, ?, ? FROM app_user u, benchmark b
                WHERE u.email = 'demo@rebalancer.local' RETURNING id
                """, Long.class, name, household, accountType);
    }

    private long lot(long portfolio, long security, String acquired, String qty, String basis) {
        return jdbc.queryForObject("""
                INSERT INTO tax_lot (portfolio_id, security_id, acquired_on, quantity, open_qty, cost_basis_per_share)
                VALUES (?, ?, CAST(? AS date), CAST(? AS numeric), CAST(? AS numeric), CAST(? AS numeric)) RETURNING id
                """, Long.class, portfolio, security, acquired, qty, qty, basis);
    }

    private long version(long portfolio) {
        em.flush();
        return jdbc.queryForObject("SELECT version FROM portfolio WHERE id = ?", Long.class, portfolio);
    }

    private BigDecimal cash(long portfolio) {
        em.flush();
        return jdbc.queryForObject("SELECT cash FROM portfolio WHERE id = ?", BigDecimal.class, portfolio);
    }
}
