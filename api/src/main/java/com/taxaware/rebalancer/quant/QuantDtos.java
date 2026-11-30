package com.taxaware.rebalancer.quant;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Shapes exchanged with the Python quant engine. The wire format is snake_case; {@link QuantClient}
 * converts, so these records (and the public API) stay camelCase like the rest of the service.
 */
public final class QuantDtos {

    private QuantDtos() {
    }

    public record PortfolioRequest(long portfolioId,
                                   LocalDate asOf) {
    }

    public record TrackingErrorRequest(long portfolioId,
                                       LocalDate asOf,
                                       Map<Long, Double> weights) {
    }

    public record TrackingError(long portfolioId,
                                LocalDate asOf,
                                double trackingError,
                                double portfolioVolatility,
                                double benchmarkVolatility,
                                int namesHeld,
                                double cashWeight) {
    }

    public record HarvestLot(long lotId,
                             LocalDate acquiredOn,
                             BigDecimal openQty,
                             BigDecimal costBasis,
                             BigDecimal loss,
                             double lossPct,
                             String term,
                             BigDecimal taxSaved) {
    }

    public record Replacement(long securityId, String ticker, double correlation) {
    }

    public record Opportunity(long securityId,
                              String ticker,
                              String sector,
                              BigDecimal price,
                              List<HarvestLot> lots,
                              BigDecimal totalLoss,
                              BigDecimal taxSaved,
                              boolean washSaleBlocked,
                              String washSaleReason,
                              List<Replacement> replacements) {
    }

    public record HarvestScan(long portfolioId,
                              LocalDate asOf,
                              double thresholdPct,
                              List<Opportunity> opportunities,
                              BigDecimal totalHarvestableLoss,
                              BigDecimal totalTaxSaved) {
    }

    public record OptimizeRequest(long portfolioId, LocalDate asOf, double lambdaTax, Double kappa,
                                  Double gainBudget, Long runId) {
    }

    public record LotSale(long lotId, long securityId, String ticker, BigDecimal shares, BigDecimal price,
                          BigDecimal costBasis, BigDecimal realizedGain, String term) {
    }

    public record Buy(long securityId, String ticker, BigDecimal shares, BigDecimal price, BigDecimal amount) {
    }

    /** A proposal from the optimizer. {@code estTaxCost} is signed: negative = lowers this year's tax. */
    public record OptimizeResult(long portfolioId, LocalDate asOf, double lambdaTax, String status, String message,
                                 double trackingErrorBefore, double trackingErrorAfter, BigDecimal estTaxCost,
                                 BigDecimal realizedShortTerm, BigDecimal realizedLongTerm,
                                 BigDecimal harvestedLosses, double turnover, BigDecimal cashAfter,
                                 List<LotSale> sells, List<Buy> buys) {
    }

    public record FrontierRequest(long portfolioId, LocalDate asOf, List<Double> lambdas) {
    }

    public record FrontierPoint(double lambdaTax, double trackingError, BigDecimal estTaxCost,
                                BigDecimal harvestedLosses, double turnover) {
    }

    public record Frontier(long portfolioId, LocalDate asOf, double trackingErrorNow, List<FrontierPoint> points) {
    }

    public record TransitionRequest(long portfolioId, LocalDate asOf, double annualGainBudget, int years,
                                    double lambdaTax) {
    }

    public record TransitionYear(int year, LocalDate asOf, double trackingErrorBefore, double trackingErrorAfter,
                                 BigDecimal realizedGain, BigDecimal estTaxCost, double turnover, int trades) {
    }

    public record TransitionPlan(long portfolioId, BigDecimal annualGainBudget, String assumption,
                                 List<TransitionYear> years) {
    }

    public record BacktestRequest(long portfolioId, double initialValue, int rebalanceDays, double lambdaTax) {
    }

    public record BacktestTaxYear(int year, BigDecimal realizedShortTerm, BigDecimal realizedLongTerm,
                                  BigDecimal tax) {
    }

    public record BacktestStrategy(String name, BigDecimal finalValue, BigDecimal taxesPaid, BigDecimal afterTaxValue,
                                   BigDecimal liquidationTax, BigDecimal afterTaxLiquidated, double totalReturn,
                                   double trackingError, double turnover, int trades, BigDecimal harvestedLosses,
                                   List<BacktestTaxYear> years) {
    }

    public record BacktestPoint(LocalDate date, BigDecimal naive, BigDecimal taxAware) {
    }

    public record Backtest(long portfolioId, LocalDate start, LocalDate end, double years, int rebalances,
                           double lambdaTax, double benchmarkReturn, BacktestStrategy naive,
                           BacktestStrategy taxAware, double pretaxDifference, double taxAlpha,
                           double taxAlphaLiquidated, String assumption, List<BacktestPoint> series) {
    }
}
