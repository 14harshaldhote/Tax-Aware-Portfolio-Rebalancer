package com.taxaware.rebalancer.corporate;

import com.taxaware.rebalancer.corporate.CorporateActionService.ActionView;
import com.taxaware.rebalancer.corporate.CorporateActionService.Request;
import com.taxaware.rebalancer.corporate.CorporateActionService.Result;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Corporate actions", description = "Splits, dividends, mergers and spin-offs applied to every holder's lots")
public class CorporateActionController {

    private final CorporateActionService service;

    public CorporateActionController(CorporateActionService service) {
        this.service = service;
    }

    @PostMapping("/admin/corporate-actions")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Record a corporate action and apply it to every portfolio holding the security (admin only)")
    public Result apply(@Valid @RequestBody Request request) {
        return service.apply(request);
    }

    @GetMapping("/corporate-actions")
    @Operation(summary = "Corporate actions applied so far, newest first")
    public List<ActionView> recent() {
        return service.recent();
    }
}
