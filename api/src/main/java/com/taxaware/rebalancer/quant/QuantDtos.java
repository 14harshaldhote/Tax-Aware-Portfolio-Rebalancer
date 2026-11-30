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
}
