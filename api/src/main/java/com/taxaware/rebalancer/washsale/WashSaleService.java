package com.taxaware.rebalancer.washsale;

import com.taxaware.rebalancer.common.Money;
import com.taxaware.rebalancer.instrument.Instrument;
import com.taxaware.rebalancer.lot.TaxLot;
import com.taxaware.rebalancer.lot.TaxLotRepository;
import com.taxaware.rebalancer.portfolio.Portfolio;
import com.taxaware.rebalancer.trade.LotClosure;
import com.taxaware.rebalancer.trade.LotClosureRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The wash-sale rule (IRC 1091), across every account of a household.
 *
 * <p>A loss is disallowed when the same or a "substantially identical" security is bought within
 * 30 days before or after the sale, in <em>any</em> account of the same taxpayer. The loss is not
 * gone, only deferred: it is added to the replacement shares' basis, and the sold shares' holding
 * period is tacked onto them. If the replacement is in an IRA there is no basis to carry it into,
 * so the loss is lost for good.
 *
 * <p>Matching is share for share, earliest first, and each share can only be used once on each
 * side: {@code lot_closure.wash_matched_qty} for the loss, {@code tax_lot.wash_matched_qty} for the
 * replacement. A replacement lot bigger than the washed loss is split, so the adjustment lands on
 * exactly the replacement shares. Two moments can create a match:
 * <ul>
 *   <li>a loss sale, against lots bought in the 30 days before it ({@link #matchSale});</li>
 *   <li>a purchase, against loss sales in the 30 days before it ({@link #matchPurchase}).</li>
 * </ul>
 * A portfolio with the BLOCK policy refuses such trades instead ({@link #recentPurchase},
 * {@link #restrictedUntil}). Either way, a loss sale puts the security on the household's
 * restricted list for 30 days, which the optimizer and harvest scan read to avoid washes.
 */
@Service
public class WashSaleService {

    private static final Logger log = LoggerFactory.getLogger(WashSaleService.class);
    public static final int WINDOW_DAYS = 30;

    /** The portfolios that count as one taxpayer for this rule, with their account types. */
    public record Household(Long id, Map<Long, Portfolio.AccountType> accounts) {
        public Set<Long> portfolioIds() {
            return accounts.keySet();
        }

        public List<Long> taxablePortfolioIds() {
            return accounts.entrySet().stream().filter(e -> e.getValue() == Portfolio.AccountType.TAXABLE)
                    .map(Map.Entry::getKey).toList();
        }
    }

    public record Restriction(long securityId, String ticker, LocalDate until, String reason) {
    }

    private final JdbcTemplate jdbc;
    private final TaxLotRepository lots;
    private final LotClosureRepository closures;
    private final EntityManager em;

    public WashSaleService(JdbcTemplate jdbc, TaxLotRepository lots, LotClosureRepository closures, EntityManager em) {
        this.jdbc = jdbc;
        this.lots = lots;
        this.closures = closures;
        this.em = em;
    }

    public Household household(long portfolioId) {
        Map<Long, Portfolio.AccountType> accounts = new LinkedHashMap<>();
        Long[] household = {null};
        jdbc.query("""
                SELECT p.id, p.account_type, p.household_id FROM portfolio p
                WHERE p.id = ? OR p.household_id = (SELECT household_id FROM portfolio WHERE id = ?)
                ORDER BY p.id
                """, rs -> {
            accounts.put(rs.getLong(1), Portfolio.AccountType.valueOf(rs.getString(2)));
            household[0] = (Long) rs.getObject(3);
        }, portfolioId, portfolioId);
        return new Household(household[0], accounts);
    }

    /**
     * Lock every portfolio of the household, in id order, and return the one asked for. A trade can
     * change lots in a sibling account (a wash-sale replacement), so it holds all of them; one global
     * order means two trades in the same household can't deadlock.
     */
    public Portfolio lockHousehold(long portfolioId) {
        Portfolio wanted = null;
        for (Long id : household(portfolioId).portfolioIds()) {
            Portfolio p = em.find(Portfolio.class, id, LockModeType.PESSIMISTIC_WRITE);
            if (id == portfolioId) {
                wanted = p;
            }
        }
        return wanted;
    }

    // ------------------------------------------------------------------ ADJUST: match and defer

    /**
     * A sale just realised these closures. Match each loss against replacement shares bought in the
     * household in the 30 days up to the sale. {@code soldLotIds} are excluded: a lot is not its own
     * replacement.
     */
    public List<Long> matchSale(Portfolio seller, Instrument instrument, LocalDate saleDate,
                                List<LotClosure> realised, Collection<Long> soldLotIds) {
        List<Long> events = new ArrayList<>();
        if (seller.getAccountType() == Portfolio.AccountType.IRA) {
            return events;   // losses inside an IRA don't count for tax at all
        }
        Household household = household(seller.getId());
        for (LotClosure closure : realised) {
            BigDecimal remaining = closure.unmatchedLossShares();
            if (remaining.signum() <= 0) {
                continue;
            }
            for (TaxLot candidate : lots.findReplacementCandidates(household.portfolioIds(),
                    substantiallyIdentical(instrument), saleDate.minusDays(WINDOW_DAYS), saleDate)) {
                if (remaining.signum() <= 0) {
                    break;
                }
                if (soldLotIds.contains(candidate.getId()) || !candidate.availableAsReplacement()) {
                    continue;
                }
                BigDecimal shares = remaining.min(candidate.getOpenQty());
                events.add(match(household, closure, saleDate, candidate, shares));
                remaining = remaining.subtract(shares);
            }
        }
        return events;
    }

    /** A purchase just created {@code bought}. Match it against unmatched losses in the 30 days before. */
    public List<Long> matchPurchase(Portfolio buyer, TaxLot bought, LocalDate buyDate) {
        List<Long> events = new ArrayList<>();
        Household household = household(buyer.getId());
        List<Long> taxable = household.taxablePortfolioIds();
        if (taxable.isEmpty()) {
            return events;
        }
        TaxLot rest = bought;
        for (LotClosure closure : closures.findUnmatchedLosses(taxable, substantiallyIdentical(bought.getInstrument()),
                buyDate.minusDays(WINDOW_DAYS), buyDate)) {
            if (rest == null || !rest.isOpen()) {
                break;
            }
            BigDecimal shares = closure.unmatchedLossShares().min(rest.getOpenQty());
            boolean wholeLot = shares.compareTo(rest.getOpenQty()) == 0;
            events.add(match(household, closure, closure.getTrade().getTradeDate(), rest, shares));
            if (wholeLot) {
                rest = null;
            }
        }
        return events;
    }

    /**
     * Wash {@code shares} of {@code closure}'s loss with {@code replacement}: split the replacement if
     * it is bigger, carry the loss into its basis (or lose it, in an IRA), tack the holding period.
     */
    private long match(Household household, LotClosure closure, LocalDate saleDate, TaxLot replacement,
                       BigDecimal shares) {
        TaxLot target = replacement;
        if (shares.compareTo(replacement.getOpenQty()) < 0) {
            target = lots.save(replacement.splitOff(shares));
        }
        BigDecimal perShare = closure.lossPerShare();
        BigDecimal disallowed = Money.cash(perShare.multiply(shares));
        boolean permanent = household.accounts().get(target.getPortfolioId()) == Portfolio.AccountType.IRA;
        if (permanent) {
            target.markWashMatched();
        } else {
            long heldDays = ChronoUnit.DAYS.between(closure.getLot().getHoldingSince(), saleDate);
            target.absorbWashSale(perShare, target.getAcquiredOn().minusDays(heldDays));
        }
        closure.disallow(shares, disallowed);
        if (!target.getPortfolioId().equals(closure.getTrade().getPortfolioId())) {
            // The replacement sits in a sibling account: its proposals were solved on the old basis.
            Portfolio sibling = Objects.requireNonNull(em.find(Portfolio.class, target.getPortfolioId()));
            em.lock(sibling, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
        }
        lots.flush();
        Long id = Objects.requireNonNull(jdbc.queryForObject("""
                INSERT INTO wash_sale_event (household_id, loss_closure_id, replacement_lot_id, shares, disallowed_loss, permanent)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, household.id(), closure.getId(), target.getId(), shares, disallowed, permanent));
        log.info("Wash sale: closure {} x {} shares washed by lot {} (portfolio {}), {} disallowed{}", closure.getId(),
                shares, target.getId(), target.getPortfolioId(), disallowed, permanent ? " permanently (IRA)" : "");
        return id;
    }

    // ------------------------------------------------------------------ BLOCK policy and restrictions

    /** The latest restriction end date covering this security anywhere in the household on {@code date}. */
    public Optional<LocalDate> restrictedUntil(long portfolioId, Instrument instrument, LocalDate date) {
        LocalDate until = jdbc.queryForObject("""
                SELECT MAX(r.until_date) FROM restricted_security r
                WHERE r.portfolio_id = ANY (?) AND r.until_date >= ? AND r.security_id = ANY (?)
                """, LocalDate.class, household(portfolioId).portfolioIds().toArray(Long[]::new), date,
                substantiallyIdentical(instrument).toArray(Long[]::new));
        return Optional.ofNullable(until);
    }

    /** Most recent household purchase of this security or a twin in the 30 days up to {@code saleDate}. */
    public Optional<LocalDate> recentPurchase(long portfolioId, Instrument instrument, LocalDate saleDate) {
        LocalDate last = jdbc.queryForObject("""
                SELECT MAX(trade_date) FROM trade
                WHERE portfolio_id = ANY (?) AND side = 'BUY' AND trade_date BETWEEN ? AND ? AND security_id = ANY (?)
                """, LocalDate.class, household(portfolioId).portfolioIds().toArray(Long[]::new),
                saleDate.minusDays(WINDOW_DAYS), saleDate, substantiallyIdentical(instrument).toArray(Long[]::new));
        return Optional.ofNullable(last);
    }

    /** After a loss sale: flag the security and its twins in every household account for the next 30 days. */
    public void restrictAfterLoss(long portfolioId, Instrument instrument, LocalDate saleDate) {
        LocalDate until = saleDate.plusDays(WINDOW_DAYS);
        for (Long pid : household(portfolioId).portfolioIds()) {
            for (Long id : substantiallyIdentical(instrument)) {
                jdbc.update("""
                        INSERT INTO restricted_security (portfolio_id, security_id, until_date, reason)
                        VALUES (?, ?, ?, 'WASH_SALE')
                        ON CONFLICT (portfolio_id, security_id)
                        DO UPDATE SET until_date = GREATEST(restricted_security.until_date, EXCLUDED.until_date)
                        """, pid, id, until);
            }
        }
    }

    public List<Restriction> activeRestrictions(long portfolioId, LocalDate date) {
        return jdbc.query("""
                SELECT r.security_id, s.ticker, r.until_date, r.reason FROM restricted_security r
                JOIN security s ON s.id = r.security_id
                WHERE r.portfolio_id = ? AND r.until_date >= ? ORDER BY r.until_date, s.ticker
                """, (rs, i) -> new Restriction(rs.getLong(1), rs.getString(2), rs.getObject(3, LocalDate.class),
                rs.getString(4)), portfolioId, date);
    }

    /** The security itself plus any other share class in its wash-sale group (GOOG and GOOGL). */
    public List<Long> substantiallyIdentical(Instrument instrument) {
        if (instrument.getWashSaleGroup() == null) {
            return List.of(instrument.getId());
        }
        return jdbc.queryForList("SELECT id FROM security WHERE wash_sale_group = ? ORDER BY id", Long.class,
                instrument.getWashSaleGroup());
    }
}
