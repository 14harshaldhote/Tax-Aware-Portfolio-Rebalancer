package com.taxaware.rebalancer.portfolio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How today's holdings performed against the index over a window: the open lots valued at each
 * day's adjusted close, next to the same starting amount held in the index at its weights. Using
 * today's holdings throughout keeps purchases and sales from showing up as jumps in the line.
 */
@Service
@Transactional(readOnly = true)
public class PortfolioHistoryService {

    public record HistoryPoint(LocalDate date, BigDecimal holdings, BigDecimal index) {
    }

    private final JdbcTemplate jdbc;

    public PortfolioHistoryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<HistoryPoint> history(long portfolioId, int days) {
        return jdbc.query("""
                WITH last AS (SELECT max(price_date) AS d FROM price_daily),
                window_days AS (
                    SELECT DISTINCT price_date FROM price_daily, last WHERE price_date > last.d - ?::int),
                start AS (SELECT min(price_date) AS d FROM window_days),
                held AS (
                    SELECT security_id, sum(open_qty) AS qty FROM tax_lot
                    WHERE portfolio_id = ? AND open_qty > 0 GROUP BY security_id),
                weights AS (
                    SELECT bw.security_id, bw.weight FROM benchmark_weight bw
                    JOIN portfolio p ON p.benchmark_id = bw.benchmark_id AND p.id = ?
                    WHERE bw.as_of = (SELECT max(as_of) FROM benchmark_weight WHERE benchmark_id = bw.benchmark_id)),
                holdings AS (
                    SELECT pd.price_date, sum(h.qty * pd.adj_close) AS v
                    FROM held h JOIN price_daily pd ON pd.security_id = h.security_id
                    JOIN window_days w ON w.price_date = pd.price_date GROUP BY pd.price_date),
                idx AS (
                    SELECT pd.price_date, sum(w.weight * pd.adj_close / s.adj_close) AS level
                    FROM weights w
                    JOIN price_daily s ON s.security_id = w.security_id AND s.price_date = (SELECT d FROM start)
                    JOIN price_daily pd ON pd.security_id = w.security_id
                    JOIN window_days wd ON wd.price_date = pd.price_date GROUP BY pd.price_date)
                SELECT h.price_date, h.v,
                       i.level / NULLIF(first_value(i.level) OVER (ORDER BY h.price_date), 0)
                           * first_value(h.v) OVER (ORDER BY h.price_date) AS idx
                FROM holdings h JOIN idx i ON i.price_date = h.price_date
                ORDER BY h.price_date
                """, (rs, i) -> new HistoryPoint(rs.getDate(1).toLocalDate(), round(rs.getBigDecimal(2)),
                round(rs.getBigDecimal(3))), days, portfolioId, portfolioId);
    }

    private static BigDecimal round(BigDecimal v) {
        return v == null ? null : v.setScale(2, RoundingMode.HALF_EVEN);
    }
}
