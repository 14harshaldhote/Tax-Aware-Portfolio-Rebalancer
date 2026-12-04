package com.taxaware.rebalancer.insight;

import com.taxaware.rebalancer.insight.AttentionService.Attention;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/attention")
@Tag(name = "Tax insight", description = "This year's realised gains, harvested losses and the yearly gains budget")
public class AttentionController {

    private final AttentionService service;

    public AttentionController(AttentionService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "What needs a person across the caller's accounts, worst first, each with a link to fix it")
    public Attention attention() {
        return service.attention();
    }
}
