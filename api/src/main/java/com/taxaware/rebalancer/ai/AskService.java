package com.taxaware.rebalancer.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.optimization.OptimizationService;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import com.taxaware.rebalancer.signing.SignedRecordService;
import com.taxaware.rebalancer.tax.TaxSummaryService;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxYear;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * "Ask the dashboard": a question in plain words, answered from this portfolio's data only. Claude gets
 * read-only tools, each fixed to the portfolio in the address, so it can't reach another account or
 * change anything. Every number in its answer is checked against what the tools returned. Without
 * Claude, common questions get a built-in answer.
 */
@Service
public class AskService {

    static final String TASK = """
            Answer the person's question about this one portfolio in 2 to 5 sentences. Use the tools to look
            things up; they return this portfolio's data as JSON. If the tools don't have the answer, say so
            and name what you can answer instead. Weights and rates in the tools are fractions.
            """;

    static final List<LanguageModel.Tool> TOOLS = List.of(
            new LanguageModel.Tool("portfolio_summary", "Value, cash, cost basis, unrealised gain and tax rates.", Map.of(), List.of()),
            new LanguageModel.Tool("holdings", "Every holding: ticker, sector, value, weight, benchmark weight, "
                    + "active weight (weight minus benchmark), unrealised gain.", Map.of(), List.of()),
            new LanguageModel.Tool("tax_summary", "Realised gains and losses, carryforward, wash sales and "
                    + "estimated tax, year by year.", Map.of(), List.of()),
            new LanguageModel.Tool("unusual_activity", "Flags found by statistics: bigger swings than usual, "
                    + "big daily moves, drift from the benchmark, large holdings.", Map.of(), List.of()),
            new LanguageModel.Tool("recent_proposals", "The last five trade proposals: status, tracking error "
                    + "before and after, estimated tax effect.", Map.of(), List.of()));

    public record Answer(String question, String text, String source, String model, String heldBackReason,
                         List<String> toolsUsed, long logId) {
    }

    private final PortfolioService portfolios;
    private final TaxSummaryService taxes;
    private final SignedRecordService records;
    private final FlagsService flags;
    private final OptimizationService runs;
    private final AiWriter writer;
    private final ObjectMapper json;

    public AskService(PortfolioService portfolios, TaxSummaryService taxes, SignedRecordService records,
            FlagsService flags, OptimizationService runs, AiWriter writer, ObjectMapper json) {
        this.portfolios = portfolios;
        this.taxes = taxes;
        this.records = records;
        this.flags = flags;
        this.runs = runs;
        this.writer = writer;
        this.json = json;
    }

    public Answer ask(long portfolioId, String question) {
        String q = question.strip();
        PortfolioSummary p = portfolios.get(portfolioId);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("portfolio", p.name());
        data.put("asOf", p.asOf() == null ? LocalDate.now().toString() : p.asOf().toString());
        Map<String, JsonNode> outputs = new ConcurrentHashMap<>();
        AiWriter.Written w = writer.write("ASK", "ask", portfolioId, TASK, data, q, template(portfolioId, q), TOOLS,
                (name, input) -> {
                    JsonNode out = json.valueToTree(tool(portfolioId, name));
                    outputs.put(name, out);
                    return out.toString();
                }, outputs);
        return new Answer(q, w.text(), w.source().name(), w.model(), w.note(), List.copyOf(outputs.keySet()), w.logId());
    }

    Object tool(long portfolioId, String name) {
        try {
            return switch (name) {
                case "portfolio_summary" -> portfolios.get(portfolioId);
                case "holdings" -> portfolios.holdings(portfolioId);
                case "tax_summary" -> {
                    records.requirePortfolioRecords(portfolioId);
                    yield taxes.summary(portfolioId);
                }
                case "unusual_activity" -> flags.flags(portfolioId);
                case "recent_proposals" -> runs.recent(portfolioId).stream().limit(5).map(AskService::brief).toList();
                default -> Map.of("error", "No such tool");
            };
        } catch (RuntimeException e) {
            return Map.of("error", "Not available: " + e.getMessage());
        }
    }

    private static Map<String, Object> brief(RunView r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("runId", r.id());
        m.put("status", r.status());
        m.put("createdAt", String.valueOf(r.createdAt()));
        m.put("trackingErrorBefore", r.trackingErrorBefore());
        m.put("trackingErrorAfter", r.trackingErrorAfter());
        m.put("estTaxCost", r.estTaxCost());
        return m;
    }

    /** Built-in answers for the common questions, from the same data the tools give. */
    String template(long portfolioId, String question) {
        String q = question.toLowerCase(Locale.ROOT);
        try {
            if (has(q, "unusual", "flag", "risk", "swing", "odd", "strange", "alert")) {
                var f = flags.flags(portfolioId).flags();
                if (f.isEmpty()) {
                    return "Nothing unusual right now: swings, daily moves, drift and concentration are all within their usual ranges.";
                }
                StringBuilder t = new StringBuilder("Here is what stands out: ");
                f.stream().limit(3).forEach(x -> t.append(x.title()).append(". "));
                return t.toString().strip();
            }
            if (has(q, "tax", "gain", "loss", "carry", "wash")) {
                records.requirePortfolioRecords(portfolioId);
                List<TaxYear> years = taxes.summary(portfolioId).years();
                if (years.isEmpty()) {
                    return "There are no realised gains or losses yet, so there is no tax to estimate.";
                }
                TaxYear y = years.stream().max(Comparator.comparingInt(TaxYear::year)).orElseThrow();
                return "In " + y.year() + ", net short-term results are " + money(y.netShortTerm())
                        + " and net long-term results are " + money(y.netLongTerm())
                        + ". The estimated tax is " + money(y.estimatedTax()) + ".";
            }
            List<Holding> h = portfolios.holdings(portfolioId);
            if (has(q, "drift", "benchmark", "overweight", "underweight", "off", "active")) {
                if (h.isEmpty()) {
                    return "There are no holdings yet.";
                }
                Holding most = h.stream().max(Comparator.comparingDouble(x -> Math.abs(num(x.activeWeight())))).orElseThrow();
                return most.ticker() + " is furthest from the benchmark: " + ExplainService.pct(num(most.weight()))
                        + " of the portfolio against " + ExplainService.pct(num(most.benchmarkWeight())) + " of the benchmark.";
            }
            if (has(q, "largest", "biggest", "top", "most")) {
                if (h.isEmpty()) {
                    return "There are no holdings yet.";
                }
                Holding top = h.get(0);
                return "The largest holding is " + top.ticker() + " at " + money(top.marketValue()) + ", "
                        + ExplainService.pct(num(top.weight())) + " of the portfolio.";
            }
            if (has(q, "worth", "value", "total", "how much", "cash", "balance")) {
                PortfolioSummary p = portfolios.get(portfolioId);
                return "The portfolio is worth " + money(p.totalValue()) + ", including " + money(p.cash())
                        + " in cash. Unrealised gain is " + money(p.unrealizedGain()) + ".";
            }
        } catch (RuntimeException e) {
            return "That isn't available right now: " + e.getMessage();
        }
        return "Without Claude set up, I can answer questions about the portfolio's value, its largest holding, "
                + "drift from the benchmark, this year's tax, and anything unusual. Try one of those.";
    }

    private static boolean has(String q, String... words) {
        for (String w : words) {
            if (q.contains(w)) {
                return true;
            }
        }
        return false;
    }

    private static String money(BigDecimal v) {
        BigDecimal x = v == null ? BigDecimal.ZERO : v;
        return (x.signum() < 0 ? "-" : "") + ExplainService.money(x.abs());
    }

    private static double num(BigDecimal b) {
        return b == null ? 0 : b.doubleValue();
    }
}
