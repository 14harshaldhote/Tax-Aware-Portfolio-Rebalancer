package com.taxaware.rebalancer.optimization;

import com.taxaware.rebalancer.quant.QuantDtos.OptimizeResult;
import com.taxaware.rebalancer.quant.QuantDtos.TradeOptions;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

public final class OptimizationDtos {

    private OptimizationDtos() {
    }

    /**
     * lambdaTax is the dial between tracking the index (0) and avoiding tax (large). Useful range is
     * roughly 0 to 0.1 because tracking error enters squared; see the frontier endpoint.
     */
    public record ProposeRequest(@DecimalMin("0") Double lambdaTax, @DecimalMin("0") Double kappa,
                                 @DecimalMin("0") Double gainBudget, RunKind kind, @Valid TradeOptions options) {

        public ProposeRequest(Double lambdaTax, Double kappa, Double gainBudget, RunKind kind) {
            this(lambdaTax, kappa, gainBudget, kind, null);
        }
    }

    public record TransitionPlanRequest(@NotNull @DecimalMin("0") Double annualGainBudget,
                                        @Min(1) @Max(10) Integer years, @DecimalMin("0") Double lambdaTax) {
    }

    public record RunView(Long id, Long portfolioId, RunKind kind, RunStatus status, BigDecimal lambdaTax,
                          OffsetDateTime createdAt, OffsetDateTime completedAt, BigDecimal trackingErrorBefore,
                          BigDecimal trackingErrorAfter, BigDecimal estTaxCost, BigDecimal estTaxSaved, String error,
                          OptimizeResult proposal, Long createdBy, Long decidedBy, OffsetDateTime decidedAt) {
    }

    public record ApprovalResult(Long runId, RunStatus status, int sells, int buys, List<Long> tradeIds,
                                 BigDecimal cashAfter) {
    }
}
