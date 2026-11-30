package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.Money;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.instrument.Instrument;
import com.taxaware.rebalancer.instrument.InstrumentRepository;
import com.taxaware.rebalancer.lot.LotAllocation;
import com.taxaware.rebalancer.lot.LotSelectors;
import com.taxaware.rebalancer.lot.TaxLot;
import com.taxaware.rebalancer.lot.TaxLotRepository;
import com.taxaware.rebalancer.lot.TaxTerm;
import com.taxaware.rebalancer.portfolio.LotMethod;
import com.taxaware.rebalancer.portfolio.Portfolio;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.pricing.PricePoint;
import com.taxaware.rebalancer.pricing.PricingService;
import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeDtos.BuyResult;
import com.taxaware.rebalancer.trade.TradeDtos.ClosureView;
import com.taxaware.rebalancer.trade.TradeDtos.SaleOutcome;
import com.taxaware.rebalancer.trade.TradeDtos.SellPreview;
import com.taxaware.rebalancer.trade.TradeDtos.SellRequest;
import com.taxaware.rebalancer.trade.TradeDtos.SellResult;
import com.taxaware.rebalancer.trade.TradeDtos.TradeView;
import com.taxaware.rebalancer.washsale.WashSaleService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes buys and sells against the lot ledger. Every sell writes one trade, one lot_closure per
 * lot slice it consumed, reduces the lots' open quantity and credits cash, all in one transaction.
 */
@Service
public class TradeService {

    private static final Logger log = LoggerFactory.getLogger(TradeService.class);

    private final PortfolioRepository portfolios;
    private final TaxLotRepository lots;
    private final TradeRepository trades;
    private final LotClosureRepository closures;
    private final InstrumentRepository instruments;
    private final PricingService pricing;
    private final LotSelectors selectors;
    private final WashSaleService washSales;

    public TradeService(PortfolioRepository portfolios, TaxLotRepository lots, TradeRepository trades,
                        LotClosureRepository closures, InstrumentRepository instruments, PricingService pricing,
                        LotSelectors selectors, WashSaleService washSales) {
        this.portfolios = portfolios;
        this.lots = lots;
        this.trades = trades;
        this.closures = closures;
        this.instruments = instruments;
        this.pricing = pricing;
        this.selectors = selectors;
        this.washSales = washSales;
    }

    /** Compare what the same sale realises under every lot method, without changing anything. */
    @Transactional(readOnly = true)
    public SellPreview previewSell(long portfolioId, long securityId, BigDecimal quantity) {
        Portfolio portfolio = portfolio(portfolioId);
        Instrument instrument = instrument(securityId);
        PricePoint price = pricing.latestPrice(securityId);
        List<TaxLot> open = lots.findOpenLots(portfolioId, securityId);
        List<SaleOutcome> outcomes = Arrays.stream(LotMethod.values())
                .map(m -> outcome(portfolio, m, selectors.forMethod(m).select(open, quantity), price))
                .toList();
        return new SellPreview(securityId, instrument.getTicker(), quantity, price.date(), outcomes);
    }

    @Transactional
    public SellResult sell(long portfolioId, SellRequest request) {
        Portfolio portfolio = portfolios.findByIdForUpdate(portfolioId)
                .orElseThrow(() -> new NotFoundException("Portfolio " + portfolioId + " not found"));
        Instrument instrument = instrument(request.securityId());
        PricePoint price = pricing.latestPrice(request.securityId());
        LotMethod method = request.method() != null ? request.method() : portfolio.getLotMethod();
        TradeReason reason = request.reason() != null ? request.reason() : TradeReason.MANUAL;

        List<LotAllocation> allocations = selectors.forMethod(method)
                .select(lots.findOpenLots(portfolioId, request.securityId()), request.quantity());
        SaleOutcome outcome = outcome(portfolio, method, allocations, price);
        boolean realisesLoss = outcome.realizedShortTerm().add(outcome.realizedLongTerm()).signum() < 0;
        if (reason == TradeReason.HARVEST && realisesLoss) {
            washSales.recentPurchase(portfolioId, instrument, price.date()).ifPresent(bought -> {
                throw new BusinessRuleException("Wash sale: " + instrument.getTicker() + " (or a substantially "
                        + "identical security) was bought on " + bought + ", within 30 days; the loss would be disallowed");
            });
        }

        Trade trade = trades.save(new Trade(portfolioId, instrument, TradeSide.SELL, request.quantity(),
                price.close(), price.date(), reason, null));
        for (LotAllocation a : allocations) {
            TaxLot lot = a.lot();
            lot.consume(a.quantity(), price.date());
            closures.save(new LotClosure(trade, lot, a.quantity(), price.close(),
                    gain(lot, a.quantity(), price.close()), TaxTerm.of(lot.getAcquiredOn(), price.date())));
        }
        portfolio.addCash(outcome.proceeds());
        if (realisesLoss) {
            washSales.restrictAfterLoss(portfolioId, instrument, price.date());
        }

        log.info("SELL portfolio={} ticker={} qty={} method={} realisedST={} realisedLT={}", portfolioId,
                instrument.getTicker(), request.quantity(), method, outcome.realizedShortTerm(),
                outcome.realizedLongTerm());
        return new SellResult(trade.getId(), instrument.getId(), instrument.getTicker(), price.date(), outcome,
                portfolio.getCash());
    }

    @Transactional
    public BuyResult buy(long portfolioId, BuyRequest request) {
        Portfolio portfolio = portfolios.findByIdForUpdate(portfolioId)
                .orElseThrow(() -> new NotFoundException("Portfolio " + portfolioId + " not found"));
        Instrument instrument = instrument(request.securityId());
        PricePoint price = pricing.latestPrice(request.securityId());
        BigDecimal quantity = Money.qty(request.quantity());
        BigDecimal cost = Money.cash(quantity.multiply(price.close()));
        if (cost.compareTo(portfolio.getCash()) > 0) {
            throw new BusinessRuleException("Insufficient cash: need " + cost + ", have " + portfolio.getCash());
        }
        washSales.restrictedUntil(portfolioId, instrument, price.date()).ifPresent(until -> {
            throw new BusinessRuleException("Wash-sale restriction: " + instrument.getTicker()
                    + " cannot be bought until after " + until);
        });
        TradeReason reason = request.reason() != null ? request.reason() : TradeReason.MANUAL;

        Trade trade = trades.save(new Trade(portfolioId, instrument, TradeSide.BUY, quantity, price.close(),
                price.date(), reason, null));
        TaxLot lot = lots.save(new TaxLot(portfolioId, instrument, price.date(), quantity, price.close()));
        portfolio.addCash(cost.negate());

        log.info("BUY portfolio={} ticker={} qty={} cost={}", portfolioId, instrument.getTicker(), quantity, cost);
        return new BuyResult(trade.getId(), lot.getId(), instrument.getId(), instrument.getTicker(), price.date(),
                quantity, price.close(), cost, portfolio.getCash());
    }

    @Transactional(readOnly = true)
    public List<TradeView> history(long portfolioId) {
        portfolio(portfolioId);
        return trades.findHistory(portfolioId).stream().map(TradeView::from).toList();
    }

    private SaleOutcome outcome(Portfolio portfolio, LotMethod method, List<LotAllocation> allocations,
                                PricePoint price) {
        LocalDate sellDate = price.date();
        BigDecimal st = BigDecimal.ZERO;
        BigDecimal lt = BigDecimal.ZERO;
        BigDecimal quantity = BigDecimal.ZERO;
        List<ClosureView> views = new ArrayList<>();
        for (LotAllocation a : allocations) {
            TaxLot lot = a.lot();
            BigDecimal g = gain(lot, a.quantity(), price.close());
            TaxTerm term = TaxTerm.of(lot.getAcquiredOn(), sellDate);
            if (term == TaxTerm.ST) {
                st = st.add(g);
            } else {
                lt = lt.add(g);
            }
            quantity = quantity.add(a.quantity());
            views.add(new ClosureView(lot.getId(), lot.getAcquiredOn(), a.quantity(), lot.getCostBasisPerShare(),
                    price.close(), g, term));
        }
        BigDecimal tax = Money.cash(st.multiply(portfolio.getTaxRateSt()).add(lt.multiply(portfolio.getTaxRateLt())));
        BigDecimal proceeds = Money.cash(quantity.multiply(price.close()));
        return new SaleOutcome(method, price.close(), proceeds, views, st, lt, tax);
    }

    static BigDecimal gain(TaxLot lot, BigDecimal quantity, BigDecimal price) {
        return Money.cash(price.subtract(lot.getCostBasisPerShare()).multiply(quantity));
    }

    private Portfolio portfolio(long id) {
        return portfolios.findById(id).orElseThrow(() -> new NotFoundException("Portfolio " + id + " not found"));
    }

    private Instrument instrument(long id) {
        return instruments.findById(id).orElseThrow(() -> new NotFoundException("Security " + id + " not found"));
    }
}
