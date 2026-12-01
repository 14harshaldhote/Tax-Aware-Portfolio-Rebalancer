package com.taxaware.rebalancer.analytics;

import com.taxaware.rebalancer.quant.QuantClient;
import com.taxaware.rebalancer.quant.QuantDtos.Attribution;
import com.taxaware.rebalancer.quant.QuantDtos.AttributionRequest;
import com.taxaware.rebalancer.quant.QuantDtos.CharityPlan;
import com.taxaware.rebalancer.quant.QuantDtos.CharityRequest;
import com.taxaware.rebalancer.quant.QuantDtos.RebalanceCheck;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.DecimalMin;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read-only analytics computed by the quant engine; access is checked per portfolio like every other read. */
@RestController
@RequestMapping("/api/v1/portfolios/{id}")
@Tag(name = "Analytics", description = "Rebalance trigger, performance attribution and charitable giving")
public class AnalyticsController {

    private final QuantClient quant;

    public AnalyticsController(QuantClient quant) {
        this.quant = quant;
    }

    @GetMapping("/rebalance-check")
    @Operation(summary = "Is a rebalance worth doing today? Tracking error, drift, idle cash and harvestable losses against limits")
    public RebalanceCheck rebalanceCheck(@PathVariable long id) {
        return quant.rebalanceCheck(id);
    }

    @GetMapping("/attribution")
    @Operation(summary = "Brinson-Fachler attribution of active return to sector allocation and stock selection")
    public Attribution attribution(@PathVariable long id,
                                   @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate start,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
                                   LocalDate end) {
        return quant.attribution(new AttributionRequest(id, start, end));
    }

    @GetMapping("/charity")
    @Operation(summary = "Which appreciated long-term lots to give in kind instead of cash, and the tax that avoids")
    public CharityPlan charity(@PathVariable long id, @RequestParam @DecimalMin("1") double amount) {
        return quant.charity(new CharityRequest(id, null, amount));
    }
}
