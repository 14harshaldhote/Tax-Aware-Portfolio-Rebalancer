package com.taxaware.rebalancer.pricing;

import com.taxaware.rebalancer.common.NotFoundException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Read-only access to prices and benchmark weights. Plain SQL via JdbcTemplate: these are
 * reporting queries over a big table, where an ORM adds nothing. (Redis caching arrives on Day 6.)
 */
@Service
public class PricingService {

    private final JdbcTemplate jdbc;

    public PricingService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public LocalDate latestPriceDate() {
        LocalDate d = jdbc.queryForObject("SELECT MAX(price_date) FROM price_daily", LocalDate.class);
        if (d == null) {
            throw new NotFoundException("No prices loaded yet; run the seed job");
        }
        return d;
    }

    /** Latest close for every security, keyed by security id. */
    public Map<Long, PricePoint> latestPrices() {
        Map<Long, PricePoint> out = new HashMap<>();
        jdbc.query("""
                SELECT DISTINCT ON (security_id) security_id, price_date, close
                FROM price_daily ORDER BY security_id, price_date DESC
                """, rs -> {
            out.put(rs.getLong(1), new PricePoint(rs.getObject(2, LocalDate.class), rs.getBigDecimal(3)));
        });
        return out;
    }

    public PricePoint latestPrice(long securityId) {
        List<PricePoint> rows = jdbc.query("""
                SELECT price_date, close FROM price_daily WHERE security_id = ?
                ORDER BY price_date DESC LIMIT 1
                """, (rs, i) -> new PricePoint(rs.getObject(1, LocalDate.class), rs.getBigDecimal(2)), securityId);
        if (rows.isEmpty()) {
            throw new NotFoundException("No price for security " + securityId);
        }
        return rows.getFirst();
    }

    /** Most recent benchmark weights, keyed by security id. */
    public Map<Long, BigDecimal> benchmarkWeights(long benchmarkId) {
        Map<Long, BigDecimal> out = new HashMap<>();
        jdbc.query("""
                SELECT security_id, weight FROM benchmark_weight
                WHERE benchmark_id = ? AND as_of = (SELECT MAX(as_of) FROM benchmark_weight WHERE benchmark_id = ?)
                """, rs -> {
            out.put(rs.getLong(1), rs.getBigDecimal(2));
        }, benchmarkId, benchmarkId);
        return out;
    }
}
