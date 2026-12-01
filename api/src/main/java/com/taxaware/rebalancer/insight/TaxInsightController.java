package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.insight.TaxYearToDateService.TaxYtd;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMin;
import java.math.BigDecimal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequestMapping("/api/v1/portfolios/{id}")
@Tag(name = "Tax insight", description = "This year's realised gains, harvested losses and the yearly gains budget")
public class TaxInsightController {

    /** A yearly limit on net realised gains; null clears it. */
    public record GainBudget(@DecimalMin("0") BigDecimal budget) {
    }

    private final TaxYearToDateService service;
    private final PortfolioService portfolios;

    public TaxInsightController(TaxYearToDateService service, PortfolioService portfolios) {
        this.service = service;
        this.portfolios = portfolios;
    }

    @GetMapping("/tax-ytd")
    @Operation(summary = "This calendar year: gains and losses by term, losses harvested, tax saved and budget used")
    public TaxYtd yearToDate(@PathVariable long id) {
        return service.yearToDate(id, portfolios.get(id).totalValue());
    }

    @PutMapping("/gain-budget")
    @Operation(summary = "Set or clear the most net gain this account should realise in a calendar year")
    public TaxYtd setBudget(@PathVariable long id, @RequestBody @jakarta.validation.Valid GainBudget body) {
        service.setBudget(id, body.budget());
        return yearToDate(id);
    }
}
