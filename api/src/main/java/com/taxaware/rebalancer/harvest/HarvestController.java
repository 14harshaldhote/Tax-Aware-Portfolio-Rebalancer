package com.taxaware.rebalancer.harvest;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.pricing.PricingService;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.HarvestScan;
import com.taxaware.rebalancer.quant.QuantDtos.TrackingError;
import com.taxaware.rebalancer.washsale.WashSaleService;
import com.taxaware.rebalancer.washsale.WashSaleService.Restriction;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolios/{id}")
@Tag(name = "Harvesting and risk", description = "Tax-loss harvest opportunities, tracking error, wash-sale restrictions")
public class HarvestController {

    private final PortfolioRepository portfolios;
    private final QuantClient quant;
    private final WashSaleService washSales;
    private final PricingService pricing;

    public HarvestController(PortfolioRepository portfolios, QuantClient quant, WashSaleService washSales,
                             PricingService pricing) {
        this.portfolios = portfolios;
        this.quant = quant;
        this.washSales = washSales;
        this.pricing = pricing;
    }

    @GetMapping("/harvest-opportunities")
    @Operation(summary = "Lots worth harvesting, the tax each saves, wash-sale status and correlated replacements")
    public HarvestScan harvestOpportunities(@PathVariable long id) {
        requirePortfolio(id);
        return quant.harvestScan(id);
    }

    @GetMapping("/risk")
    @Operation(summary = "Ex-ante tracking error and volatility versus the benchmark")
    public TrackingError risk(@PathVariable long id) {
        requirePortfolio(id);
        return quant.trackingError(id, null);
    }

    @GetMapping("/restrictions")
    @Operation(summary = "Securities that cannot be bought yet because of a recent loss sale")
    public List<Restriction> restrictions(@PathVariable long id) {
        requirePortfolio(id);
        return washSales.activeRestrictions(id, pricing.latestPriceDate());
    }

    private void requirePortfolio(long id) {
        if (!portfolios.existsById(id)) {
            throw new NotFoundException("Portfolio " + id + " not found");
        }
    }
}
