package com.taxaware.rebalancer.washsale;

import com.taxaware.rebalancer.instrument.Instrument;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Enforces the wash-sale rule at execution time.
 *
 * <p>IRS rule: a loss is disallowed if the same or a "substantially identical" security is bought
 * within 30 days before or after the sale. This service covers both sides:
 * <ul>
 *   <li>before: a harvest sale is refused if the security (or its share-class twin) was bought in
 *       the previous 30 days;</li>
 *   <li>after: any sale that realises a net loss puts the security and its twins on the restricted
 *       list for the next 30 days, and buys of restricted securities are refused.</li>
 * </ul>
 * The quant engine checks the same rule when proposing trades; this is the last line of defence,
 * because data can change between a proposal and its approval.
 */
@Service
public class WashSaleService {

    public static final int WINDOW_DAYS = 30;

    private final JdbcTemplate jdbc;

    public WashSaleService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The latest restriction end date covering this security on {@code date}, if any. */
    public Optional<LocalDate> restrictedUntil(long portfolioId, Instrument instrument, LocalDate date) {
        LocalDate until = jdbc.queryForObject("""
                SELECT MAX(r.until_date) FROM restricted_security r
                WHERE r.portfolio_id = ? AND r.until_date >= ? AND r.security_id = ANY (?)
                """, LocalDate.class, portfolioId, date, idArray(instrument));
        return Optional.ofNullable(until);
    }

    /** Most recent purchase of this security or a twin in the 30 days up to {@code saleDate}. */
    public Optional<LocalDate> recentPurchase(long portfolioId, Instrument instrument, LocalDate saleDate) {
        LocalDate last = jdbc.queryForObject("""
                SELECT MAX(trade_date) FROM trade
                WHERE portfolio_id = ? AND side = 'BUY' AND trade_date BETWEEN ? AND ? AND security_id = ANY (?)
                """, LocalDate.class, portfolioId, saleDate.minusDays(WINDOW_DAYS), saleDate, idArray(instrument));
        return Optional.ofNullable(last);
    }

    /** After a loss sale: block buying the security and its twins for the next 30 days. */
    public void restrictAfterLoss(long portfolioId, Instrument instrument, LocalDate saleDate) {
        LocalDate until = saleDate.plusDays(WINDOW_DAYS);
        for (Long id : substantiallyIdentical(instrument)) {
            jdbc.update("""
                    INSERT INTO restricted_security (portfolio_id, security_id, until_date, reason)
                    VALUES (?, ?, ?, 'WASH_SALE')
                    ON CONFLICT (portfolio_id, security_id)
                    DO UPDATE SET until_date = GREATEST(restricted_security.until_date, EXCLUDED.until_date)
                    """, portfolioId, id, until);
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
    List<Long> substantiallyIdentical(Instrument instrument) {
        if (instrument.getWashSaleGroup() == null) {
            return List.of(instrument.getId());
        }
        return jdbc.queryForList("SELECT id FROM security WHERE wash_sale_group = ? ORDER BY id", Long.class,
                instrument.getWashSaleGroup());
    }

    private Long[] idArray(Instrument instrument) {
        return substantiallyIdentical(instrument).toArray(Long[]::new);
    }

    public record Restriction(long securityId, String ticker, LocalDate until, String reason) {
    }
}
