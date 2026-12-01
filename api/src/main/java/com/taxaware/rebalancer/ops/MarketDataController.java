package com.taxaware.rebalancer.ops;

import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.MarketDataHealth;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/market-data")
@Tag(name = "Market data", description = "Is the price data current and complete?")
public class MarketDataController {

    private final QuantClient quant;

    public MarketDataController(QuantClient quant) {
        this.quant = quant;
    }

    @GetMapping("/health")
    @Operation(summary = "Latest close versus the last trading day that should have closed (NYSE calendar, New York time)")
    public MarketDataHealth health() {
        return quant.marketDataHealth();
    }
}
