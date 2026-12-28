package com.taxaware.rebalancer.signing;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.signing.RecordKeyring.PublicKeyView;
import com.taxaware.rebalancer.signing.SignedRecordService.IntegrityReport;
import com.taxaware.rebalancer.signing.SignedRecordService.RecordView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Quantum-safe signed records: public keys, downloads and the integrity report.
 *
 * <p>Access to portfolio and run paths is checked by PortfolioAccessInterceptor (membership plus role),
 * like every other portfolio endpoint. Each download is checked before it is handed out.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Signed records", description = "ML-DSA signed trades, approvals, tax statements and audit checkpoints")
public class SigningController {

    private final SignedRecordService records;
    private final RecordContents contents;
    private final RecordKeyring keyring;

    public SigningController(SignedRecordService records, RecordContents contents, RecordKeyring keyring) {
        this.records = records;
        this.contents = contents;
        this.keyring = keyring;
    }

    @GetMapping("/signing-keys")
    @Operation(summary = "Public keys for checking signed records, by key id, each with its one allowed algorithm (no sign-in)")
    public ResponseEntity<List<PublicKeyView>> keys() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
                .body(keyring.publicKeys());
    }

    @GetMapping("/portfolios/{id}/trades/{tradeId}/record")
    @Operation(summary = "A trade's signed record, checked before it is returned")
    public RecordView trade(@PathVariable long id, @PathVariable long tradeId) {
        if (records.tradePortfolio(tradeId) != id) {
            throw new NotFoundException("Trade " + tradeId + " not found");
        }
        if (!records.tradeNeedsRecord(tradeId)) {
            throw new NotFoundException("Trade " + tradeId + " was imported, not booked here, so it has no signed record");
        }
        return records.require(RecordKind.TRADE, RecordContents.tradeSubject(tradeId), id);
    }

    @GetMapping("/optimizations/{runId}/record")
    @Operation(summary = "An approved proposal's signed record: maker, checker and booked trades")
    public RecordView approval(@PathVariable long runId) {
        return records.require(RecordKind.RUN_APPROVAL, RecordContents.runSubject(runId), null);
    }

    @PostMapping("/portfolios/{id}/tax-statements/{year}")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Sign the household's statement for a finished tax year (once)")
    public RecordView issueStatement(@PathVariable long id, @PathVariable int year) {
        return records.issueTaxStatement(id, year);
    }

    @GetMapping("/portfolios/{id}/tax-statements/{year}")
    @Operation(summary = "Download a signed tax statement; refused if the ledger no longer matches it")
    public RecordView statement(@PathVariable long id, @PathVariable int year) {
        return records.require(RecordKind.TAX_STATEMENT, contents.taxSubject(id, year), id);
    }

    @PostMapping("/admin/audit/checkpoints")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Sign the audit chain's current head now (also runs nightly)")
    public RecordView checkpoint() {
        return records.checkpointAudit();
    }

    @GetMapping("/admin/integrity")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Check everything: audit chain, every signed record, gaps in record numbers, missing records")
    public IntegrityReport integrity() {
        return records.integrity();
    }
}
