package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.lot.TaxTerm;
import com.taxaware.rebalancer.portfolio.LotMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Request and response shapes for the trade endpoints. */
public final class TradeDtos {

    private TradeDtos() {
    }

    /** Sell shares. {@code method} overrides the portfolio's default lot method for this sale only. */
    public record SellRequest(
            @NotNull Long securityId,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
            LotMethod method,
            TradeReason reason) {
    }

    public record BuyRequest(
            @NotNull Long securityId,
            @NotNull @DecimalMin(value = "0", inclusive = false) BigDecimal quantity,
            TradeReason reason) {
    }

    public record ClosureView(Long lotId, LocalDate acquiredOn, BigDecimal quantity, BigDecimal costBasisPerShare,
                              BigDecimal proceedsPerShare, BigDecimal realizedGain, TaxTerm term) {
    }

    /**
     * What a sale realises. {@code estimatedTax} is signed: negative means the sale lowers the tax
     * bill (a harvested loss). Flat rates, no netting between buckets: a simplification.
     * {@code method} is FIFO, HIFO, or SPECIFIC_LOT when the lots were chosen by the optimizer.
     */
    public record SaleOutcome(String method, BigDecimal price, BigDecimal proceeds, List<ClosureView> closures,
                              BigDecimal realizedShortTerm, BigDecimal realizedLongTerm, BigDecimal estimatedTax) {
    }

    public record SellPreview(Long securityId, String ticker, BigDecimal quantity, LocalDate priceDate,
                              List<SaleOutcome> outcomes) {
    }

    /** {@code disallowedLoss}: the part of this sale's loss deferred by the wash-sale rule (0 if none). */
    public record SellResult(Long tradeId, Long securityId, String ticker, LocalDate tradeDate, SaleOutcome outcome,
                             BigDecimal cashAfter, BigDecimal disallowedLoss, int washSaleMatches) {
    }

    public record BuyResult(Long tradeId, Long lotId, Long securityId, String ticker, LocalDate tradeDate,
                            BigDecimal quantity, BigDecimal price, BigDecimal cost, BigDecimal cashAfter,
                            int washSaleMatches) {
    }

    public record TradeView(Long id, LocalDate tradeDate, TradeSide side, Long securityId, String ticker,
                            BigDecimal quantity, BigDecimal price, TradeReason reason) {
        public static TradeView from(Trade t) {
            return new TradeView(t.getId(), t.getTradeDate(), t.getSide(), t.getInstrument().getId(),
                    t.getInstrument().getTicker(), t.getQuantity(), t.getPrice(), t.getReason());
        }
    }
}
