package com.taxaware.rebalancer.portfolio;

import com.taxaware.rebalancer.lot.TaxTerm;
import java.math.BigDecimal;
import java.time.LocalDate;

public final class PortfolioDtos {

    private PortfolioDtos() {
    }

    public record PortfolioSummary(Long id, String name, LotMethod lotMethod, LocalDate asOf, BigDecimal cash,
                                   BigDecimal marketValue, BigDecimal totalValue, BigDecimal costBasis,
                                   BigDecimal unrealizedGain, int openLots, BigDecimal taxRateShortTerm,
                                   BigDecimal taxRateLongTerm, BigDecimal harvestThreshold, String accountNumber) {
    }

    /**
     * One position. {@code activeWeight} = weight minus benchmark weight: positive means overweight
     * versus the index. These differences are what tracking error measures.
     */
    public record Holding(Long securityId, String ticker, String name, String sector, BigDecimal quantity,
                          BigDecimal price, BigDecimal marketValue, BigDecimal weight, BigDecimal benchmarkWeight,
                          BigDecimal activeWeight, BigDecimal costBasis, BigDecimal unrealizedGain, int lots) {
    }

    public record LotView(Long lotId, Long securityId, String ticker, LocalDate acquiredOn, long daysHeld,
                          TaxTerm term, BigDecimal quantity, BigDecimal openQty, BigDecimal costBasisPerShare,
                          BigDecimal price, BigDecimal marketValue, BigDecimal unrealizedGain,
                          BigDecimal unrealizedGainPct) {
    }
}
