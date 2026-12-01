package com.taxaware.rebalancer.corporate;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.Money;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.instrument.Instrument;
import com.taxaware.rebalancer.instrument.InstrumentRepository;
import com.taxaware.rebalancer.lot.TaxLot;
import com.taxaware.rebalancer.lot.TaxLotRepository;
import com.taxaware.rebalancer.portfolio.Portfolio;
import com.taxaware.rebalancer.security.CurrentUser;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Corporate actions change lots without anyone trading. Each is applied to every portfolio that
 * held the security before the ex-date, in one transaction, and recorded per portfolio so it can
 * never be applied twice.
 *
 * <ul>
 *   <li><b>Split</b> (and reverse split): more shares, lower basis per share, same total basis and
 *       holding period. No tax event.</li>
 *   <li><b>Cash dividend</b>: cash in, taxed as income (not a capital gain); lots unchanged.</li>
 *   <li><b>Stock merger</b> (tax-free reorganisation): old shares are exchanged for new ones. The
 *       old lot's total basis and holding period carry over; no gain is realised.</li>
 *   <li><b>Spin-off</b>: holders receive shares of a new company. Part of the parent's basis moves
 *       to the new lots (the allocation the issuer publishes on Form 8937); holding period carries over.</li>
 * </ul>
 * Lots bought on or after the ex-date already trade at the post-action price, so they are left alone.
 * Every affected portfolio's version is bumped: proposals solved on the old lots become stale.
 */
@Service
public class CorporateActionService {

    private static final Logger log = LoggerFactory.getLogger(CorporateActionService.class);

    public enum Kind { SPLIT, CASH_DIVIDEND, STOCK_MERGER, SPINOFF }

    public record Request(@NotNull Long securityId, @NotNull Kind kind, @NotNull LocalDate exDate, BigDecimal ratio,
                          BigDecimal cashPerShare, Long newSecurityId, BigDecimal basisAllocation) {
    }

    public record Applied(long portfolioId, BigDecimal shares, BigDecimal cash) {
    }

    public record Result(long actionId, Kind kind, String ticker, LocalDate exDate, List<Applied> portfolios) {
    }

    public record ActionView(long id, String ticker, Kind kind, LocalDate exDate, BigDecimal ratio,
                             BigDecimal cashPerShare, String newTicker, BigDecimal basisAllocation, int portfolios) {
    }

    private final JdbcTemplate jdbc;
    private final EntityManager em;
    private final TaxLotRepository lots;
    private final InstrumentRepository instruments;
    private final AuditService audit;

    public CorporateActionService(JdbcTemplate jdbc, EntityManager em, TaxLotRepository lots,
                                  InstrumentRepository instruments, AuditService audit) {
        this.jdbc = jdbc;
        this.em = em;
        this.lots = lots;
        this.instruments = instruments;
        this.audit = audit;
    }

    @Transactional
    public Result apply(Request r) {
        validate(r);
        Instrument security = instrument(r.securityId());
        Instrument target = r.newSecurityId() == null ? null : instrument(r.newSecurityId());
        long actionId;
        try {
            actionId = Objects.requireNonNull(jdbc.queryForObject("""
                    INSERT INTO corporate_action (security_id, kind, ex_date, ratio, cash_per_share, new_security_id,
                                                  basis_allocation, created_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id
                    """, Long.class, r.securityId(), r.kind().name(), r.exDate(), r.ratio(), r.cashPerShare(),
                    r.newSecurityId(), r.basisAllocation(), CurrentUser.find().map(CurrentUser::id).orElse(null)));
        } catch (DuplicateKeyException e) {
            throw new BusinessRuleException("A " + r.kind() + " for " + security.getTicker() + " on " + r.exDate()
                    + " has already been applied");
        }

        // Every portfolio holding it before the ex-date, locked in id order (the global lock order).
        List<Long> holders = jdbc.queryForList("""
                SELECT DISTINCT portfolio_id FROM tax_lot
                WHERE security_id = ? AND open_qty > 0 AND acquired_on < ? ORDER BY portfolio_id
                """, Long.class, r.securityId(), r.exDate());
        List<Applied> applied = new ArrayList<>();
        for (Long pid : holders) {
            Portfolio portfolio = em.find(Portfolio.class, pid, LockModeType.PESSIMISTIC_FORCE_INCREMENT);
            List<TaxLot> held = lots.findOpenLots(pid, r.securityId()).stream()
                    .filter(l -> l.getAcquiredOn().isBefore(r.exDate())).toList();
            BigDecimal shares = held.stream().map(TaxLot::getOpenQty).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal cash = BigDecimal.ZERO;
            switch (r.kind()) {
                case SPLIT -> held.forEach(l -> l.applySplit(r.ratio()));
                case CASH_DIVIDEND -> {
                    cash = Money.cash(shares.multiply(r.cashPerShare()));
                    portfolio.addCash(cash);
                }
                case STOCK_MERGER -> held.forEach(l -> {
                    BigDecimal newQty = l.getOpenQty().multiply(r.ratio()).setScale(6, RoundingMode.HALF_EVEN);
                    BigDecimal totalBasis = l.getOpenQty().multiply(l.getCostBasisPerShare());
                    lots.save(new TaxLot(pid, target, l.getAcquiredOn(), l.getHoldingSince(), newQty,
                            totalBasis.divide(newQty, 6, RoundingMode.HALF_EVEN)));
                    l.exchangeOut(r.exDate());
                });
                case SPINOFF -> held.forEach(l -> {
                    BigDecimal newQty = l.getOpenQty().multiply(r.ratio()).setScale(6, RoundingMode.HALF_EVEN);
                    BigDecimal movedBasis = l.getOpenQty().multiply(l.getCostBasisPerShare()).multiply(r.basisAllocation());
                    lots.save(new TaxLot(pid, target, l.getAcquiredOn(), l.getHoldingSince(), newQty,
                            movedBasis.divide(newQty, 6, RoundingMode.HALF_EVEN)));
                    l.keepBasisFraction(BigDecimal.ONE.subtract(r.basisAllocation()));
                });
                default -> throw new IllegalStateException();
            }
            jdbc.update("INSERT INTO corporate_action_application (action_id, portfolio_id, shares, cash_amount) VALUES (?, ?, ?, ?)",
                    actionId, pid, shares, cash);
            audit.record("CORPORATE_ACTION", "corporate_action", actionId, pid, Map.of("kind", r.kind().name(),
                    "ticker", security.getTicker(), "shares", shares, "cash", cash));
            applied.add(new Applied(pid, shares, cash));
        }
        log.info("Applied {} {} ex {} to {} portfolios", r.kind(), security.getTicker(), r.exDate(), applied.size());
        return new Result(actionId, r.kind(), security.getTicker(), r.exDate(), applied);
    }

    @Transactional(readOnly = true)
    public List<ActionView> recent() {
        return jdbc.query("""
                SELECT a.id, s.ticker, a.kind, a.ex_date, a.ratio, a.cash_per_share, n.ticker, a.basis_allocation,
                       (SELECT COUNT(*) FROM corporate_action_application x WHERE x.action_id = a.id)
                FROM corporate_action a JOIN security s ON s.id = a.security_id
                LEFT JOIN security n ON n.id = a.new_security_id
                ORDER BY a.ex_date DESC, a.id DESC LIMIT 100
                """, (rs, i) -> new ActionView(rs.getLong(1), rs.getString(2), Kind.valueOf(rs.getString(3)),
                rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getString(7),
                rs.getBigDecimal(8), rs.getInt(9)));
    }

    private static void validate(Request r) {
        boolean ok = switch (r.kind()) {
            case SPLIT -> positive(r.ratio());
            case CASH_DIVIDEND -> positive(r.cashPerShare());
            case STOCK_MERGER -> positive(r.ratio()) && r.newSecurityId() != null;
            case SPINOFF -> positive(r.ratio()) && r.newSecurityId() != null && r.basisAllocation() != null
                    && r.basisAllocation().signum() > 0 && r.basisAllocation().compareTo(BigDecimal.ONE) < 0;
        };
        if (!ok) {
            throw new BusinessRuleException(switch (r.kind()) {
                case SPLIT -> "A split needs a positive ratio (new shares per old share)";
                case CASH_DIVIDEND -> "A dividend needs a positive cashPerShare";
                case STOCK_MERGER -> "A merger needs a positive ratio and newSecurityId";
                case SPINOFF -> "A spin-off needs ratio, newSecurityId and a basisAllocation between 0 and 1";
            });
        }
        if (r.newSecurityId() != null && r.newSecurityId().equals(r.securityId())) {
            throw new BusinessRuleException("newSecurityId must differ from securityId");
        }
    }

    private static boolean positive(BigDecimal v) {
        return v != null && v.signum() > 0;
    }

    private Instrument instrument(long id) {
        return instruments.findById(id).orElseThrow(() -> new NotFoundException("Security " + id + " not found"));
    }
}
