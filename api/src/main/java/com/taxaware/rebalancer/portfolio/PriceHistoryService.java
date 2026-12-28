package com.taxaware.rebalancer.portfolio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Daily adjusted closes of every security a portfolio holds, on one shared date axis, plus the
 * portfolio's index as a level that starts at 100. The dashboard's quant charts (returns,
 * volatility, correlation, drawdowns, 3D surfaces) are all computed in the browser from this one
 * response, so the API stays a thin, cacheable read.
 */
@Service
@Transactional(readOnly = true)
public class PriceHistoryService {

    /** One held security. {@code closes[i]} is the close on {@code dates[i]}, or null if it did not trade. */
    public record SecurityPrices(long securityId, String ticker, String name, String sector, BigDecimal quantity,
            List<BigDecimal> closes) {
    }

    public record PriceHistory(long portfolioId, List<LocalDate> dates, List<SecurityPrices> securities,
            List<BigDecimal> index) {
    }

    private record Held(long id, String ticker, String name, String sector, BigDecimal qty) {
    }

    private final JdbcTemplate jdbc;

    public PriceHistoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public PriceHistory prices(long portfolioId, int days) {
        List<Held> held = jdbc.query("""
                SELECT s.id, s.ticker, s.name, s.sector, sum(l.open_qty)
                FROM tax_lot l JOIN security s ON s.id = l.security_id
                WHERE l.portfolio_id = ? AND l.open_qty > 0
                GROUP BY s.id, s.ticker, s.name, s.sector
                ORDER BY sum(l.open_qty * coalesce(
                    (SELECT adj_close FROM price_daily p WHERE p.security_id = s.id ORDER BY price_date DESC LIMIT 1), 0)) DESC,
                    s.ticker
                """, (rs, i) -> new Held(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getBigDecimal(5)), portfolioId);

        Map<Long, BigDecimal> weights = new HashMap<>();
        jdbc.query("""
                SELECT bw.security_id, bw.weight FROM benchmark_weight bw
                JOIN portfolio p ON p.benchmark_id = bw.benchmark_id AND p.id = ?
                WHERE bw.as_of = (SELECT max(as_of) FROM benchmark_weight WHERE benchmark_id = bw.benchmark_id)
                """, rs -> {
            weights.put(rs.getLong(1), rs.getBigDecimal(2));
        }, portfolioId);

        Map<Long, Map<LocalDate, BigDecimal>> closes = new HashMap<>();
        TreeSet<LocalDate> dates = new TreeSet<>();
        jdbc.query("""
                WITH last AS (SELECT max(price_date) AS d FROM price_daily)
                SELECT pd.security_id, pd.price_date, pd.adj_close
                FROM price_daily pd, last
                WHERE pd.price_date > last.d - ?::int
                  AND (pd.security_id IN (SELECT security_id FROM tax_lot WHERE portfolio_id = ? AND open_qty > 0)
                       OR pd.security_id IN (SELECT bw.security_id FROM benchmark_weight bw
                                             JOIN portfolio p ON p.benchmark_id = bw.benchmark_id AND p.id = ?))
                """, rs -> {
            LocalDate d = rs.getDate(2).toLocalDate();
            dates.add(d);
            closes.computeIfAbsent(rs.getLong(1), k -> new HashMap<>()).put(d, rs.getBigDecimal(3));
        }, days, portfolioId, portfolioId);

        List<LocalDate> axis = new ArrayList<>(dates);
        List<SecurityPrices> out = new ArrayList<>();
        for (Held h : held) {
            Map<LocalDate, BigDecimal> c = closes.getOrDefault(h.id(), Map.of());
            List<BigDecimal> series = new ArrayList<>(axis.size());
            for (LocalDate d : axis) {
                series.add(c.get(d));
            }
            out.add(new SecurityPrices(h.id(), h.ticker(), h.name(), h.sector(), h.qty(), series));
        }
        return new PriceHistory(portfolioId, axis, out, index(axis, weights, closes));
    }

    /**
     * The index as a level starting at 100: each member's weight times its growth since the first
     * day, summed. A member missing on a day keeps its last close, so a gap is not a crash.
     */
    static List<BigDecimal> index(List<LocalDate> axis, Map<Long, BigDecimal> weights,
            Map<Long, Map<LocalDate, BigDecimal>> closes) {
        List<BigDecimal> out = new ArrayList<>(axis.size());
        if (axis.isEmpty() || weights.isEmpty()) {
            return out;
        }
        Map<Long, BigDecimal> first = new LinkedHashMap<>();
        Map<Long, BigDecimal> last = new HashMap<>();
        double totalWeight = 0;
        for (var w : weights.entrySet()) {
            Map<LocalDate, BigDecimal> c = closes.get(w.getKey());
            if (c == null || c.isEmpty()) {
                continue;
            }
            BigDecimal start = c.entrySet().stream().min(Map.Entry.comparingByKey()).orElseThrow().getValue();
            if (start.signum() > 0) {
                first.put(w.getKey(), start);
                totalWeight += w.getValue().doubleValue();
            }
        }
        for (LocalDate d : axis) {
            double level = 0;
            for (var f : first.entrySet()) {
                BigDecimal px = closes.get(f.getKey()).get(d);
                if (px != null) {
                    last.put(f.getKey(), px);
                }
                BigDecimal now = last.getOrDefault(f.getKey(), f.getValue());
                level += weights.get(f.getKey()).doubleValue() * now.doubleValue() / f.getValue().doubleValue();
            }
            out.add(totalWeight == 0 ? null
                    : BigDecimal.valueOf(100 * level / totalWeight).setScale(4, RoundingMode.HALF_EVEN));
        }
        return out;
    }
}
