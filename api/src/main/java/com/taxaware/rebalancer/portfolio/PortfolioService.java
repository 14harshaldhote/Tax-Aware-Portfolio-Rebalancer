package com.taxaware.rebalancer.portfolio;

import com.taxaware.rebalancer.common.Money;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.instrument.Instrument;
import com.taxaware.rebalancer.lot.TaxLot;
import com.taxaware.rebalancer.lot.TaxLotRepository;
import com.taxaware.rebalancer.lot.TaxTerm;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.LotView;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import com.taxaware.rebalancer.pricing.PricePoint;
import com.taxaware.rebalancer.pricing.PricingService;
import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.security.CurrentUser;
import com.taxaware.rebalancer.security.FieldCipher;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read side of the ledger: valuations, holdings and lot detail, all marked to the latest close. */
@Service
@Transactional(readOnly = true)
public class PortfolioService {

    private static final MathContext MC = MathContext.DECIMAL64;

    private final PortfolioRepository portfolios;
    private final TaxLotRepository lots;
    private final PricingService pricing;
    private final FieldCipher cipher;
    private final AuditService audit;

    public PortfolioService(PortfolioRepository portfolios, TaxLotRepository lots, PricingService pricing,
                            FieldCipher cipher, AuditService audit) {
        this.portfolios = portfolios;
        this.lots = lots;
        this.pricing = pricing;
        this.cipher = cipher;
        this.audit = audit;
    }

    /** Store the custodian account number encrypted; only the last four digits ever leave the API. */
    @Transactional
    public PortfolioSummary setAccountNumber(long id, String accountNumber) {
        Portfolio p = portfolio(id);
        p.setAccountNumberEnc(cipher.encrypt(accountNumber));
        portfolios.saveAndFlush(p);
        // The audit row records that it changed and the masked value, never the number itself.
        audit.record("ACCOUNT_NUMBER_SET", "portfolio", id, id, Map.of("masked", FieldCipher.mask(accountNumber)));
        return summarise(p, lots.findOpenLots(id), pricing.latestPrices());
    }

    /** The portfolios the caller is a member of (all of them for an admin). */
    public List<PortfolioSummary> list() {
        Map<Long, PricePoint> prices = pricing.latestPrices();
        CurrentUser user = CurrentUser.get();
        var visible = user.admin() ? portfolios.findAllByOrderByIdAsc() : portfolios.findAllForMember(user.id());
        return visible.stream()
                .map(p -> summarise(p, lots.findOpenLots(p.getId()), prices))
                .toList();
    }

    /** One page of the caller's portfolios, by id. Valued against one price snapshot. */
    public Page<PortfolioSummary> page(int page, int size) {
        Map<Long, PricePoint> prices = pricing.latestPrices();
        CurrentUser user = CurrentUser.get();
        PageRequest request = PageRequest.of(page, size, Sort.by("id"));
        Page<Portfolio> visible = user.admin() ? portfolios.findAllBy(request)
                : portfolios.findPageForMember(user.id(), request);
        return visible.map(p -> summarise(p, lots.findOpenLots(p.getId()), prices));
    }

    public PortfolioSummary get(long id) {
        return summarise(portfolio(id), lots.findOpenLots(id), pricing.latestPrices());
    }

    public List<Holding> holdings(long id) {
        Portfolio p = portfolio(id);
        List<TaxLot> open = lots.findOpenLots(id);
        Map<Long, PricePoint> prices = pricing.latestPrices();
        Map<Long, BigDecimal> benchmark = pricing.benchmarkWeights(p.getBenchmarkId());
        BigDecimal total = summarise(p, open, prices).totalValue();

        Map<Instrument, List<TaxLot>> bySecurity = open.stream().collect(Collectors.groupingBy(
                TaxLot::getInstrument, LinkedHashMap::new, Collectors.toList()));
        List<Holding> out = new ArrayList<>();
        bySecurity.forEach((instrument, lotsOfSecurity) -> {
            BigDecimal price = prices.get(instrument.getId()).close();
            BigDecimal qty = lotsOfSecurity.stream().map(TaxLot::getOpenQty).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal basis = lotsOfSecurity.stream().map(l -> l.getOpenQty().multiply(l.getCostBasisPerShare()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal value = qty.multiply(price);
            BigDecimal weight = ratio(value, total);
            BigDecimal bw = benchmark.getOrDefault(instrument.getId(), BigDecimal.ZERO).setScale(6, RoundingMode.HALF_EVEN);
            out.add(new Holding(instrument.getId(), instrument.getTicker(), instrument.getName(), instrument.getSector(),
                    qty, price, Money.cash(value), weight, bw, weight.subtract(bw), Money.cash(basis),
                    Money.cash(value.subtract(basis)), lotsOfSecurity.size()));
        });
        out.sort(Comparator.comparing(Holding::marketValue).reversed());
        return out;
    }

    public List<LotView> lots(long id, Long securityId) {
        portfolio(id);
        Map<Long, PricePoint> prices = pricing.latestPrices();
        LocalDate asOf = pricing.latestPriceDate();
        List<TaxLot> open = securityId == null ? lots.findOpenLots(id) : lots.findOpenLots(id, securityId);
        return open.stream().map(l -> {
            BigDecimal price = prices.get(l.getInstrument().getId()).close();
            BigDecimal value = l.getOpenQty().multiply(price);
            BigDecimal basis = l.getOpenQty().multiply(l.getCostBasisPerShare());
            BigDecimal gainPct = ratio(price.subtract(l.getCostBasisPerShare()), l.getCostBasisPerShare());
            return new LotView(l.getId(), l.getInstrument().getId(), l.getInstrument().getTicker(), l.getAcquiredOn(),
                    ChronoUnit.DAYS.between(l.getHoldingSince(), asOf), TaxTerm.of(l.getHoldingSince(), asOf),
                    l.getQuantity(), l.getOpenQty(), l.getCostBasisPerShare(), price, Money.cash(value),
                    Money.cash(value.subtract(basis)), gainPct);
        }).toList();
    }

    private PortfolioSummary summarise(Portfolio p, List<TaxLot> open, Map<Long, PricePoint> prices) {
        BigDecimal value = BigDecimal.ZERO;
        BigDecimal basis = BigDecimal.ZERO;
        for (TaxLot l : open) {
            value = value.add(l.getOpenQty().multiply(prices.get(l.getInstrument().getId()).close()));
            basis = basis.add(l.getOpenQty().multiply(l.getCostBasisPerShare()));
        }
        LocalDate asOf = prices.values().stream().map(PricePoint::date).max(Comparator.naturalOrder()).orElse(null);
        return new PortfolioSummary(p.getId(), p.getName(), p.getLotMethod(), asOf, p.getCash(), Money.cash(value),
                Money.cash(value.add(p.getCash())), Money.cash(basis), Money.cash(value.subtract(basis)), open.size(),
                p.getTaxRateSt(), p.getTaxRateLt(), p.getTlhThresholdPct(),
                FieldCipher.mask(cipher.decrypt(p.getAccountNumberEnc())));
    }

    private static BigDecimal ratio(BigDecimal num, BigDecimal den) {
        if (den.signum() == 0) {
            return BigDecimal.ZERO;
        }
        return num.divide(den, MC).setScale(6, RoundingMode.HALF_EVEN);
    }

    private Portfolio portfolio(long id) {
        return portfolios.findById(id).orElseThrow(() -> new NotFoundException("Portfolio " + id + " not found"));
    }
}
