package com.taxaware.rebalancer.portfolio;

import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.LotView;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolios")
@Tag(name = "Portfolios", description = "Valuations, holdings and tax lots")
public class PortfolioController {

    private final PortfolioService service;

    public PortfolioController(PortfolioService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "List portfolios with market value and unrealised gain")
    public List<PortfolioSummary> list() {
        return service.list();
    }

    @GetMapping("/{id}")
    @Operation(summary = "One portfolio's summary")
    public PortfolioSummary get(@PathVariable long id) {
        return service.get(id);
    }

    @GetMapping("/{id}/holdings")
    @Operation(summary = "Positions with weight versus benchmark weight, largest first")
    public List<Holding> holdings(@PathVariable long id) {
        return service.holdings(id);
    }

    @GetMapping("/{id}/lots")
    @Operation(summary = "Open tax lots with unrealised gain and holding period, optionally for one security")
    public List<LotView> lots(@PathVariable long id, @RequestParam(required = false) Long securityId) {
        return service.lots(id, securityId);
    }
}
