package com.taxaware.rebalancer.ai;

import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import com.taxaware.rebalancer.portfolio.PriceHistoryService;
import com.taxaware.rebalancer.portfolio.PriceHistoryService.PriceHistory;
import com.taxaware.rebalancer.portfolio.PriceHistoryService.SecurityPrices;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unusual activity, found with plain statistics and no AI: the same data always gives the same flags,
 * and each flag says which numbers set it off.
 *
 * <ul>
 *   <li>Swings: the portfolio's daily moves over the last month against the year before it.</li>
 *   <li>Big move: a holding's last daily move against its own usual move (z-score).</li>
 *   <li>Drift: a holding far above or below its weight in the benchmark.</li>
 *   <li>Concentration: one holding is a large share of the portfolio.</li>
 * </ul>
 */
@Service
public class FlagsService {

    static final int RECENT = 21;
    static final int BASELINE = 252;
    static final double SWING_RATIO = 1.5;
    static final double MOVE_Z = 4.0;
    static final double DRIFT = 0.03;
    static final double CONCENTRATION = 0.10;

    public enum Severity { INFO, WARN }

    public record Flag(String kind, Severity severity, String ticker, String title, String detail,
                       Map<String, Double> numbers) {
    }

    public record Flags(long portfolioId, LocalDate asOf, List<Flag> flags) {
    }

    private final PriceHistoryService prices;
    private final PortfolioService portfolios;

    public FlagsService(PriceHistoryService prices, PortfolioService portfolios) {
        this.prices = prices;
        this.portfolios = portfolios;
    }

    @Transactional(readOnly = true)
    public Flags flags(long portfolioId) {
        List<Holding> holdings = portfolios.holdings(portfolioId);
        PriceHistory history = prices.prices(portfolioId, 400);
        List<Flag> out = new ArrayList<>();
        out.addAll(swings(history));
        out.addAll(bigMoves(history));
        out.addAll(drift(holdings));
        out.addAll(concentration(holdings));
        out.sort(Comparator.comparing((Flag f) -> f.severity() == Severity.WARN ? 0 : 1));
        LocalDate asOf = history.dates().isEmpty() ? null : history.dates().get(history.dates().size() - 1);
        return new Flags(portfolioId, asOf, out);
    }

    static List<Flag> swings(PriceHistory h) {
        double[] value = portfolioValue(h);
        double[] r = returns(value);
        if (r.length < RECENT + 60) {
            return List.of();
        }
        int end = r.length;
        int baseStart = Math.max(0, end - RECENT - BASELINE);
        double recent = sd(r, end - RECENT, end);
        double usual = sd(r, baseStart, end - RECENT);
        if (usual <= 0) {
            return List.of();
        }
        double ratio = recent / usual;
        if (ratio < SWING_RATIO) {
            return List.of();
        }
        double annualRecent = recent * Math.sqrt(252);
        double annualUsual = usual * Math.sqrt(252);
        return List.of(new Flag("SWINGS", ratio >= 2 ? Severity.WARN : Severity.INFO, null,
                String.format("Bigger swings than usual: %.1f times the past year", ratio),
                String.format("Over the last %d trading days the portfolio moved about %.1f%% a year (annualised), against "
                        + "%.1f%% over the year before. Nothing is wrong by itself, but a client may notice.",
                        RECENT, annualRecent * 100, annualUsual * 100),
                ordered("ratio", ratio, "recentVolatility", annualRecent, "usualVolatility", annualUsual)));
    }

    static List<Flag> bigMoves(PriceHistory h) {
        List<Flag> out = new ArrayList<>();
        for (SecurityPrices s : h.securities()) {
            double[] c = filled(s.closes());
            double[] r = returns(c);
            if (r.length < 60) {
                continue;
            }
            double last = r[r.length - 1];
            double usual = sd(r, Math.max(0, r.length - 1 - BASELINE), r.length - 1);
            if (usual <= 0) {
                continue;
            }
            double z = last / usual;
            if (Math.abs(z) >= MOVE_Z) {
                out.add(new Flag("BIG_MOVE", Severity.WARN, s.ticker(),
                        String.format("%s moved %s%.1f%% on the last day", s.ticker(), last >= 0 ? "+" : "", last * 100),
                        String.format("That is %.1f times its usual daily move of %.1f%%. Check the news before trading it.",
                                Math.abs(z), usual * 100),
                        ordered("move", last, "zScore", z, "usualMove", usual)));
            }
        }
        return out;
    }

    static List<Flag> drift(List<Holding> holdings) {
        return holdings.stream()
                .filter(x -> x.activeWeight() != null && Math.abs(x.activeWeight().doubleValue()) >= DRIFT)
                .sorted(Comparator.comparing((Holding x) -> -Math.abs(x.activeWeight().doubleValue())))
                .limit(5)
                .map(x -> {
                    double a = x.activeWeight().doubleValue();
                    return new Flag("DRIFT", Math.abs(a) >= 2 * DRIFT ? Severity.WARN : Severity.INFO, x.ticker(),
                            String.format("%s is %.1f points %s the benchmark", x.ticker(), Math.abs(a) * 100,
                                    a > 0 ? "above" : "below"),
                            String.format("It is %.1f%% of the portfolio against %.1f%% of the benchmark.",
                                    num(x.weight()) * 100, num(x.benchmarkWeight()) * 100),
                            ordered("activeWeight", a, "weight", num(x.weight()), "benchmarkWeight", num(x.benchmarkWeight())));
                })
                .toList();
    }

    static List<Flag> concentration(List<Holding> holdings) {
        return holdings.stream()
                .filter(x -> num(x.weight()) >= CONCENTRATION)
                .map(x -> new Flag("CONCENTRATION", Severity.INFO, x.ticker(),
                        String.format("%s is %.1f%% of the portfolio", x.ticker(), num(x.weight()) * 100),
                        "One holding this large means its news moves the whole account.",
                        ordered("weight", num(x.weight()))))
                .toList();
    }

    /** The account's value each day from today's share counts; a missing close keeps the last one. */
    static double[] portfolioValue(PriceHistory h) {
        int n = h.dates().size();
        double[] v = new double[n];
        for (SecurityPrices s : h.securities()) {
            double q = num(s.quantity());
            double[] c = filled(s.closes());
            for (int i = 0; i < n && i < c.length; i++) {
                v[i] += q * c[i];
            }
        }
        return v;
    }

    static double[] filled(List<BigDecimal> closes) {
        double[] out = new double[closes.size()];
        double last = Double.NaN;
        for (int i = 0; i < out.length; i++) {
            BigDecimal c = closes.get(i);
            if (c != null) {
                last = c.doubleValue();
            }
            out[i] = last;
        }
        // leading gaps take the first close
        double first = Double.NaN;
        for (double d : out) {
            if (!Double.isNaN(d)) {
                first = d;
                break;
            }
        }
        for (int i = 0; i < out.length && Double.isNaN(out[i]); i++) {
            out[i] = first;
        }
        return out;
    }

    static double[] returns(double[] level) {
        List<Double> r = new ArrayList<>();
        for (int i = 1; i < level.length; i++) {
            if (level[i - 1] > 0 && !Double.isNaN(level[i]) && !Double.isNaN(level[i - 1])) {
                r.add(level[i] / level[i - 1] - 1);
            }
        }
        return r.stream().mapToDouble(Double::doubleValue).toArray();
    }

    static double sd(double[] x, int from, int to) {
        int n = to - from;
        if (n < 2) {
            return 0;
        }
        double mean = 0;
        for (int i = from; i < to; i++) {
            mean += x[i];
        }
        mean /= n;
        double ss = 0;
        for (int i = from; i < to; i++) {
            ss += (x[i] - mean) * (x[i] - mean);
        }
        return Math.sqrt(ss / (n - 1));
    }

    private static double num(BigDecimal b) {
        return b == null ? 0 : b.doubleValue();
    }

    private static Map<String, Double> ordered(Object... kv) {
        Map<String, Double> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], (Double) kv[i + 1]);
        }
        return m;
    }
}
