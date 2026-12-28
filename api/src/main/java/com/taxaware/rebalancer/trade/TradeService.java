package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.audit.AuditService;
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
import com.taxaware.rebalancer.signing.SignedRecordService;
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
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final AuditService audit;
    private final SignedRecordService records;

    public TradeService(PortfolioRepository portfolios, TaxLotRepository lots, TradeRepository trades,
                        LotClosureRepository closures, InstrumentRepository instruments, PricingService pricing,
                        LotSelectors selectors, WashSaleService washSales, AuditService audit,
                        SignedRecordService records) {
        this.portfolios = portfolios;
        this.lots = lots;
        this.trades = trades;
        this.closures = closures;
        this.instruments = instruments;
        this.pricing = pricing;
        this.selectors = selectors;
        this.washSales = washSales;
        this.audit = audit;
        this.records = records;
    }

    /** Compare what the same sale realises under every lot method, without changing anything. */
    @Transactional(readOnly = true)
    public SellPreview previewSell(long portfolioId, long securityId, BigDecimal quantity) {
        Portfolio portfolio = portfolio(portfolioId);
        Instrument instrument = instrument(securityId);
        PricePoint price = pricing.latestPrice(securityId);
        List<TaxLot> open = lots.findOpenLots(portfolioId, securityId);
        List<SaleOutcome> outcomes = Arrays.stream(LotMethod.values())
                .map(m -> outcome(portfolio, m.name(), selectors.forMethod(m).select(open, quantity), price))
                .toList();
        return new SellPreview(securityId, instrument.getTicker(), quantity, price.date(), outcomes);
    }

    @Transactional
    public SellResult sell(long portfolioId, SellRequest request) {
        Portfolio portfolio = lockPortfolio(portfolioId);
        LotMethod method = request.method() != null ? request.method() : portfolio.getLotMethod();
        List<LotAllocation> allocations = selectors.forMethod(method)
                .select(lots.findOpenLots(portfolioId, request.securityId()), request.quantity());
        return executeSell(portfolio, instrument(request.securityId()), allocations, method.name(),
                request.reason() != null ? request.reason() : TradeReason.MANUAL, null);
    }

    /**
     * Sell exact shares from named lots (the optimizer already chose them). If {@code reason} is null
     * it is HARVEST for a net loss and {@code defaultReason} otherwise.
     */
    @Transactional
    public SellResult sellLots(long portfolioId, long securityId, Map<Long, BigDecimal> sharesByLot,
                               TradeReason defaultReason, Long runId) {
        Portfolio portfolio = lockPortfolio(portfolioId);
        Map<Long, TaxLot> open = new HashMap<>();
        lots.findOpenLots(portfolioId, securityId).forEach(l -> open.put(l.getId(), l));
        List<LotAllocation> allocations = new ArrayList<>();
        sharesByLot.forEach((lotId, shares) -> {
            TaxLot lot = open.get(lotId);
            if (lot == null) {
                throw new BusinessRuleException("Lot " + lotId + " is not an open lot of security " + securityId);
            }
            if (shares.compareTo(lot.getOpenQty()) > 0) {
                throw new BusinessRuleException("Lot " + lotId + " has only " + lot.getOpenQty() + " shares open");
            }
            allocations.add(new LotAllocation(lot, shares));
        });
        PricePoint price = pricing.latestPrice(securityId);
        BigDecimal net = allocations.stream().map(a -> gain(a.lot(), a.quantity(), price.close()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        TradeReason reason = net.signum() < 0 ? TradeReason.HARVEST : defaultReason;
        return executeSell(portfolio, instrument(securityId), allocations, "SPECIFIC_LOT", reason, runId);
    }

    private SellResult executeSell(Portfolio portfolio, Instrument instrument, List<LotAllocation> allocations,
                                   String methodLabel, TradeReason reason, Long runId) {
        long portfolioId = portfolio.getId();
        PricePoint price = pricing.latestPrice(instrument.getId());
        SaleOutcome outcome = outcome(portfolio, methodLabel, allocations, price);
        BigDecimal quantity = allocations.stream().map(LotAllocation::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
        boolean realisesLoss = outcome.realizedShortTerm().add(outcome.realizedLongTerm()).signum() < 0;
        boolean block = portfolio.getWashSalePolicy() == Portfolio.WashSalePolicy.BLOCK;
        if (block && reason == TradeReason.HARVEST && realisesLoss) {
            washSales.recentPurchase(portfolioId, instrument, price.date()).ifPresent(bought -> {
                throw new BusinessRuleException("Wash sale: " + instrument.getTicker() + " (or a substantially "
                        + "identical security) was bought on " + bought + ", within 30 days; the loss would be disallowed");
            });
        }

        Trade trade = trades.save(new Trade(portfolioId, instrument, TradeSide.SELL, quantity,
                price.close(), price.date(), reason, runId));
        List<LotClosure> realised = new ArrayList<>();
        for (LotAllocation a : allocations) {
            TaxLot lot = a.lot();
            lot.consume(a.quantity(), price.date());
            realised.add(closures.save(new LotClosure(trade, lot, a.quantity(), price.close(),
                    gain(lot, a.quantity(), price.close()), TaxTerm.of(lot.getHoldingSince(), price.date()))));
        }
        int matches = 0;
        if (!block && realisesLoss) {
            // ADJUST: the sale goes through; any loss washed by a recent purchase is deferred into it.
            matches = washSales.matchSale(portfolio, instrument, price.date(), realised,
                    allocations.stream().map(a -> a.lot().getId()).toList()).size();
        }
        BigDecimal disallowed = realised.stream().map(LotClosure::getDisallowedLoss).reduce(BigDecimal.ZERO, BigDecimal::add);
        portfolio.addCash(outcome.proceeds());
        if (realisesLoss) {
            washSales.restrictAfterLoss(portfolioId, instrument, price.date());
        }

        audit.record("TRADE_SELL", "trade", trade.getId(), portfolioId, Map.of(
                "ticker", instrument.getTicker(), "quantity", quantity, "price", price.close(), "reason", reason.name(),
                "method", methodLabel, "runId", runId == null ? "" : runId.toString(),
                "realizedShortTerm", outcome.realizedShortTerm(), "realizedLongTerm", outcome.realizedLongTerm()));
        // Signed in the same transaction: the trade and its quantum-safe record commit together.
        records.signTrade(trade.getId());
        log.info("SELL portfolio={} ticker={} qty={} method={} reason={} run={} realisedST={} realisedLT={}",
                portfolioId, instrument.getTicker(), quantity, methodLabel, reason, runId,
                outcome.realizedShortTerm(), outcome.realizedLongTerm());
        return new SellResult(trade.getId(), instrument.getId(), instrument.getTicker(), price.date(), outcome,
                portfolio.getCash(), disallowed, matches);
    }

    @Transactional
    public BuyResult buy(long portfolioId, BuyRequest request) {
        return buy(portfolioId, request, null);
    }

    @Transactional
    public BuyResult buy(long portfolioId, BuyRequest request, Long runId) {
        Portfolio portfolio = lockPortfolio(portfolioId);
        Instrument instrument = instrument(request.securityId());
        PricePoint price = pricing.latestPrice(request.securityId());
        BigDecimal quantity = Money.qty(request.quantity());
        BigDecimal cost = Money.cash(quantity.multiply(price.close()));
        if (cost.compareTo(portfolio.getCash()) > 0) {
            throw new BusinessRuleException("Insufficient cash: need " + cost + ", have " + portfolio.getCash());
        }
        boolean block = portfolio.getWashSalePolicy() == Portfolio.WashSalePolicy.BLOCK;
        if (block) {
            washSales.restrictedUntil(portfolioId, instrument, price.date()).ifPresent(until -> {
                throw new BusinessRuleException("Wash-sale restriction: " + instrument.getTicker()
                        + " cannot be bought until after " + until);
            });
        }
        TradeReason reason = request.reason() != null ? request.reason() : TradeReason.MANUAL;

        Trade trade = trades.save(new Trade(portfolioId, instrument, TradeSide.BUY, quantity, price.close(),
                price.date(), reason, runId));
        TaxLot lot = lots.save(new TaxLot(portfolioId, instrument, price.date(), quantity, price.close()));
        portfolio.addCash(cost.negate());
        // ADJUST: a purchase within 30 days after a household loss sale washes that loss into this lot.
        int matches = block ? 0 : washSales.matchPurchase(portfolio, lot, price.date()).size();

        audit.record("TRADE_BUY", "trade", trade.getId(), portfolioId, Map.of(
                "ticker", instrument.getTicker(), "quantity", quantity, "price", price.close(), "cost", cost,
                "reason", reason.name(), "runId", runId == null ? "" : runId.toString()));
        records.signTrade(trade.getId());
        log.info("BUY portfolio={} ticker={} qty={} cost={}", portfolioId, instrument.getTicker(), quantity, cost);
        return new BuyResult(trade.getId(), lot.getId(), instrument.getId(), instrument.getTicker(), price.date(),
                quantity, price.close(), cost, portfolio.getCash(), matches);
    }

    @Transactional(readOnly = true)
    public List<TradeView> history(long portfolioId) {
        portfolio(portfolioId);
        return trades.findHistory(portfolioId).stream().map(TradeView::from).toList();
    }

    private SaleOutcome outcome(Portfolio portfolio, String method, List<LotAllocation> allocations,
                                PricePoint price) {
        LocalDate sellDate = price.date();
        BigDecimal st = BigDecimal.ZERO;
        BigDecimal lt = BigDecimal.ZERO;
        BigDecimal quantity = BigDecimal.ZERO;
        List<ClosureView> views = new ArrayList<>();
        for (LotAllocation a : allocations) {
            TaxLot lot = a.lot();
            BigDecimal g = gain(lot, a.quantity(), price.close());
            TaxTerm term = TaxTerm.of(lot.getHoldingSince(), sellDate);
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

    /** Locks the whole household (a wash sale can touch a sibling account's lots), in id order. */
    private Portfolio lockPortfolio(long id) {
        Portfolio p = washSales.lockHousehold(id);
        if (p == null) {
            throw new NotFoundException("Portfolio " + id + " not found");
        }
        return p;
    }

    private Portfolio portfolio(long id) {
        return portfolios.findById(id).orElseThrow(() -> new NotFoundException("Portfolio " + id + " not found"));
    }

    private Instrument instrument(long id) {
        return instruments.findById(id).orElseThrow(() -> new NotFoundException("Security " + id + " not found"));
    }
}
