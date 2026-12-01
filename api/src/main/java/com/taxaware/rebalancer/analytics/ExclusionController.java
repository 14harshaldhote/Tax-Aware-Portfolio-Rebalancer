package com.taxaware.rebalancer.analytics;

import com.taxaware.rebalancer.audit.AuditService;
import com.taxaware.rebalancer.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A client's exclusion list (ESG screens, employer stock). The optimizer never buys these and tracks
 * the benchmark without them. Reading needs VIEW; replacing the list needs TRADE and is audited.
 */
@RestController
@RequestMapping("/api/v1/portfolios/{id}/exclusions")
@Tag(name = "Analytics", description = "Rebalance trigger, performance attribution and charitable giving")
public class ExclusionController {

    public record Exclusion(long securityId, String ticker, String sector, String reason) {
    }

    public record ExclusionUpdate(@NotNull @Size(max = 200) List<@NotNull Long> securityIds, String reason) {
    }

    private final JdbcTemplate jdbc;
    private final AuditService audit;

    public ExclusionController(JdbcTemplate jdbc, AuditService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping
    @Operation(summary = "Securities this portfolio will not buy")
    public List<Exclusion> list(@PathVariable long id) {
        return jdbc.query("""
                SELECT e.security_id, s.ticker, s.sector, e.reason FROM portfolio_exclusion e
                JOIN security s ON s.id = e.security_id WHERE e.portfolio_id = ? ORDER BY s.ticker
                """, (rs, i) -> new Exclusion(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)), id);
    }

    @PutMapping
    @Transactional
    @Operation(summary = "Replace the exclusion list (e.g. an ESG screen); takes effect on the next proposal")
    public List<Exclusion> replace(@PathVariable long id, @Valid @RequestBody ExclusionUpdate update) {
        String reason = update.reason() == null || update.reason().isBlank() ? "ESG" : update.reason().trim();
        Long user = CurrentUser.find().map(CurrentUser::id).orElse(null);
        jdbc.update("DELETE FROM portfolio_exclusion WHERE portfolio_id = ?", id);
        for (Long sid : update.securityIds().stream().distinct().toList()) {
            jdbc.update("INSERT INTO portfolio_exclusion (portfolio_id, security_id, reason, created_by) VALUES (?, ?, ?, ?)",
                    id, sid, reason, user);
        }
        audit.record("EXCLUSIONS_SET", "portfolio", id, id, Map.of("securityIds", update.securityIds(), "reason", reason));
        return list(id);
    }
}
