package com.taxaware.rebalancer.quant;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Pattern;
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

    /**
     * Trading constraints for a proposal; null fields take the engine's defaults (5 bp spread,
     * fractional shares, no sector limit, no cash reserve, Ledoit-Wolf risk model).
     */
    public record TradeOptions(@DecimalMin("0") @DecimalMax("500") Double spreadBps, Boolean wholeShares,
                               @DecimalMin("0.001") @DecimalMax("1") Double maxSectorActive,
                               @DecimalMin("0") @DecimalMax("0.5") Double cashTarget,
                               @Pattern(regexp = "sample|ledoit_wolf|factor") String riskModel,
                               List<Long> excludedIds) {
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
                                 List<LotSale> sells, List<Buy> buys, BigDecimal estTradingCost) {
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

    public record BacktestRequest(long portfolioId, double initialValue, int rebalanceDays, double lambdaTax,
                                  double spreadBps, String trigger) {
    }

    public record BacktestTaxYear(int year, BigDecimal realizedShortTerm, BigDecimal realizedLongTerm,
                                  BigDecimal tax) {
    }

    public record BacktestStrategy(String name, BigDecimal finalValue, BigDecimal taxesPaid, BigDecimal afterTaxValue,
                                   BigDecimal liquidationTax, BigDecimal afterTaxLiquidated, double totalReturn,
                                   double trackingError, double turnover, int trades, BigDecimal harvestedLosses,
                                   List<BacktestTaxYear> years, BigDecimal tradingCosts, int rebalances,
                                   BigDecimal delistingGain) {
    }

    public record BacktestPoint(LocalDate date, BigDecimal naive, BigDecimal taxAware) {
    }

    public record Backtest(long portfolioId, LocalDate start, LocalDate end, double years, int rebalances,
                           double lambdaTax, double benchmarkReturn, BacktestStrategy naive,
                           BacktestStrategy taxAware, double pretaxDifference, double taxAlpha,
                           double taxAlphaLiquidated, String assumption, List<BacktestPoint> series,
                           int reconstitutions, int delistings, String trigger) {
    }

    public record RebalanceCheck(long portfolioId, LocalDate asOf, boolean shouldRebalance, List<String> reasons,
                                 double trackingError, double maxDrift, String maxDriftTicker,
                                 BigDecimal harvestableLoss, double cashWeight) {
    }

    public record AttributionRequest(long portfolioId, LocalDate start, LocalDate end) {
    }

    public record SectorAttribution(String sector, double portfolioWeight, double benchmarkWeight,
                                    double portfolioReturn, double benchmarkReturn, double allocation,
                                    double selection, double interaction) {
    }

    public record Attribution(long portfolioId, LocalDate start, LocalDate end, double portfolioReturn,
                              double benchmarkReturn, double activeReturn, List<SectorAttribution> sectors,
                              String assumption) {
    }

    public record CharityRequest(long portfolioId, LocalDate asOf, double amount) {
    }

    public record DonationLot(long lotId, long securityId, String ticker, LocalDate acquiredOn, BigDecimal shares,
                              BigDecimal marketValue, BigDecimal unrealizedGain, BigDecimal taxAvoided) {
    }

    public record CharityPlan(long portfolioId, LocalDate asOf, BigDecimal target, BigDecimal donatedValue,
                              BigDecimal taxAvoided, List<DonationLot> lots, String note) {
    }

    /**
     * Is the price data fit to trade on? status is OK, STALE (the latest close is older than the last
     * trading day that should have closed), INCOMPLETE (some securities have no price on the latest
     * date) or EMPTY. Dates are New York exchange dates.
     */
    public record MarketDataHealth(String status, LocalDate expectedDate, LocalDate latestDate, boolean tradingDay,
                                   String exchangeTime, List<String> stale, List<String> missingOnLatest,
                                   List<String> suspectMoves, List<String> notes) {
        public boolean ok() {
            return "OK".equals(status);
        }
    }
}
