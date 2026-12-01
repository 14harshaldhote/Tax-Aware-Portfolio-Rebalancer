package com.taxaware.rebalancer.backtest;

import com.taxaware.rebalancer.quant.QuantDtos.Backtest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Backtest", description = "Naive rebalancer vs tax-aware optimiser over the price history: tax alpha")
public class BacktestController {

    private final BacktestService service;

    public BacktestController(BacktestService service) {
        this.service = service;
    }

    @GetMapping("/portfolios/{id}/backtest")
    @Operation(summary = "Backtest both strategies from cash with this portfolio's benchmark and tax rates (cached)")
    public Backtest backtest(@PathVariable long id,
                             @RequestParam(defaultValue = "1.0") @DecimalMin("0") @DecimalMax("10") double lambda,
                             @RequestParam(defaultValue = "21") @Min(5) @Max(252) int rebalanceDays,
                             @RequestParam(defaultValue = "1000000") @DecimalMin("1000") double initialValue,
                             @RequestParam(defaultValue = "5") @DecimalMin("0") @DecimalMax("500") double spreadBps,
                             @RequestParam(defaultValue = "calendar") @Pattern(regexp = "calendar|threshold")
                             String trigger) {
        return service.run(id, lambda, rebalanceDays, initialValue, spreadBps, trigger);
    }
}
