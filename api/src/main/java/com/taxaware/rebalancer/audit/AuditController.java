package com.taxaware.rebalancer.audit;

import com.taxaware.rebalancer.audit.AuditService.AuditEvent;
import com.taxaware.rebalancer.audit.AuditService.Verification;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@Tag(name = "Audit", description = "Append-only, hash-chained record of who did what")
public class AuditController {

    private final AuditService audit;

    public AuditController(AuditService audit) {
        this.audit = audit;
    }

    @GetMapping("/portfolios/{id}/audit")
    @Operation(summary = "Audit events for a portfolio, newest first")
    public List<AuditEvent> forPortfolio(@PathVariable long id, @RequestParam(defaultValue = "0") @Min(0) int page,
                                         @RequestParam(defaultValue = "50") @Min(1) @Max(200) int size) {
        return audit.forPortfolio(id, page, size);
    }

    @GetMapping("/admin/audit/verify")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Recompute the hash chain; reports the first tampered row, if any (admin only)")
    public Verification verify() {
        return audit.verify();
    }
}
