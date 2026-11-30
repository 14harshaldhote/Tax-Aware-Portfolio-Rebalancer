package com.taxaware.rebalancer.optimization;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ApprovalResult;
import com.taxaware.rebalancer.optimization.OptimizationDtos.ProposeRequest;
import com.taxaware.rebalancer.optimization.OptimizationDtos.RunView;
import com.taxaware.rebalancer.optimization.OptimizationDtos.TransitionPlanRequest;
import com.taxaware.rebalancer.portfolio.PortfolioRepository;
import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.Frontier;
import com.taxaware.rebalancer.quant.QuantDtos.TransitionPlan;
import com.taxaware.rebalancer.quant.QuantDtos.TransitionRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Optimisation", description = "Tax-aware rebalancing proposals, approval, frontier and transitions")
public class OptimizationController {

    private final OptimizationService service;
    private final QuantClient quant;
    private final PortfolioRepository portfolios;

    public OptimizationController(OptimizationService service, QuantClient quant, PortfolioRepository portfolios) {
        this.service = service;
        this.quant = quant;
        this.portfolios = portfolios;
    }

    @PostMapping("/portfolios/{id}/optimizations")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "Queue a proposal (tracking error squared + lambda x tax cost); poll the run until COMPLETED")
    public RunView propose(@PathVariable long id, @Valid @RequestBody ProposeRequest request) {
        return service.propose(id, request);
    }

    @GetMapping("/portfolios/{id}/optimizations")
    @Operation(summary = "The 20 most recent proposals for a portfolio")
    public List<RunView> recent(@PathVariable long id) {
        return service.recent(id);
    }

    @GetMapping("/optimizations/{runId}")
    @Operation(summary = "One proposal with its trades and before/after metrics")
    public RunView get(@PathVariable long runId) {
        return service.get(runId);
    }

    @PostMapping("/optimizations/{runId}/approve")
    @Operation(summary = "Execute the proposal's trades in one transaction")
    public ApprovalResult approve(@PathVariable long runId) {
        return service.approve(runId);
    }

    @PostMapping("/optimizations/{runId}/reject")
    @Operation(summary = "Reject a proposal; nothing is traded")
    public RunView reject(@PathVariable long runId) {
        return service.reject(runId);
    }

    @GetMapping("/portfolios/{id}/frontier")
    @Operation(summary = "Tax-efficient frontier: tracking error against tax cost as lambda varies")
    public Frontier frontier(@PathVariable long id) {
        requirePortfolio(id);
        return quant.frontier(id);
    }

    @PostMapping("/portfolios/{id}/transition-plan")
    @Operation(summary = "Plan a multi-year move into the index under a yearly net-gain budget")
    public TransitionPlan transitionPlan(@PathVariable long id, @Valid @RequestBody TransitionPlanRequest request) {
        requirePortfolio(id);
        return quant.transition(new TransitionRequest(id, null, request.annualGainBudget(),
                request.years() != null ? request.years() : 3,
                request.lambdaTax() != null ? request.lambdaTax() : 0.01));
    }

    private void requirePortfolio(long id) {
        if (!portfolios.existsById(id)) {
            throw new NotFoundException("Portfolio " + id + " not found");
        }
    }
}
