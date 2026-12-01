package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.insight.PreTradeCheckService.PreTrade;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/optimizations/{runId}")
@Tag(name = "Optimisation", description = "Tax-aware rebalancing proposals, approval, frontier and transitions")
public class PreTradeCheckController {

    private final PreTradeCheckService service;

    public PreTradeCheckController(PreTradeCheckService service) {
        this.service = service;
    }

    @GetMapping("/checks")
    @Operation(summary = "Pre-trade checklist for a proposal: four-eyes, restrictions, cash, gains budget, tracking error, prices")
    public PreTrade checks(@PathVariable long runId) {
        return service.checks(runId);
    }
}
