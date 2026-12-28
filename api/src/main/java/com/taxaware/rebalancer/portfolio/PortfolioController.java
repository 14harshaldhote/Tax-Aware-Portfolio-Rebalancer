package com.taxaware.rebalancer.portfolio;

import com.taxaware.rebalancer.portfolio.PortfolioDtos.Holding;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.LotView;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolios")
@Tag(name = "Portfolios", description = "Valuations, holdings and tax lots")
public class PortfolioController {

    private final PortfolioService service;
    private final PortfolioHistoryService history;
    private final PriceHistoryService prices;

    public PortfolioController(PortfolioService service, PortfolioHistoryService history, PriceHistoryService prices) {
        this.service = service;
        this.history = history;
        this.prices = prices;
    }

    @GetMapping("/{id}/prices")
    @Operation(summary = "Daily closes of every held security over the last N days, plus the index level from 100")
    public PriceHistoryService.PriceHistory prices(
            @PathVariable long id,
            @RequestParam(defaultValue = "730") @jakarta.validation.constraints.Min(30)
            @jakarta.validation.constraints.Max(1830) int days) {
        return prices.prices(id, days);
    }

    @GetMapping("/{id}/history")
    @Operation(summary = "Today's holdings valued over the last N days, next to the same amount in the index")
    public List<PortfolioHistoryService.HistoryPoint> history(
            @PathVariable long id,
            @RequestParam(defaultValue = "365") @jakarta.validation.constraints.Min(5)
            @jakarta.validation.constraints.Max(1100) int days) {
        return history.history(id, days);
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

    public record AccountNumberRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Pattern(regexp = "[A-Za-z0-9-]{4,34}", message = "4 to 34 letters, digits or dashes")
            String accountNumber) {
    }

    @PutMapping("/{id}/account-number")
    @Operation(summary = "Set the custodian account number (stored AES-256-GCM encrypted, returned masked)")
    public PortfolioSummary setAccountNumber(@PathVariable long id, @Valid @RequestBody AccountNumberRequest request) {
        return service.setAccountNumber(id, request.accountNumber());
    }

    @GetMapping("/{id}/lots")
    @Operation(summary = "Open tax lots with unrealised gain and holding period, optionally for one security")
    public List<LotView> lots(@PathVariable long id, @RequestParam(required = false) Long securityId) {
        return service.lots(id, securityId);
    }
}
