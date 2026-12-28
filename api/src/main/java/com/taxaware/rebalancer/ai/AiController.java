package com.taxaware.rebalancer.ai;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Plain-words help. Every route sits under a portfolio or a run, so the access check that guards the
 * rest of the API guards these too: reads need VIEW, the letter and questions are read-only POSTs,
 * drafting needs TRADE and approving needs APPROVE.
 */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Assistant", description = "Unusual-activity flags, plain-words explanations, tax letters and questions")
public class AiController {

    public record TaxLetterRequest(@Min(1900) @Max(2100) Integer year) {
    }

    public record Question(@NotBlank @Size(max = 500) String question) {
    }

    public record Status(boolean claude, String model) {
    }

    public record EditRequest(@NotBlank @Size(max = 4000) String text) {
    }

    private final FlagsService flags;
    private final ExplainService explain;
    private final TaxLetterService letters;
    private final AskService ask;
    private final AiWriter writer;
    private final LanguageModel model;

    public AiController(FlagsService flags, ExplainService explain, TaxLetterService letters, AskService ask,
            AiWriter writer, LanguageModel model) {
        this.flags = flags;
        this.explain = explain;
        this.letters = letters;
        this.ask = ask;
        this.writer = writer;
        this.model = model;
    }

    @GetMapping("/assistant")
    @Operation(summary = "Is Claude set up, and which model answers")
    public Status status() {
        return new Status(model.available(), model.name());
    }

    @GetMapping("/portfolios/{id}/flags")
    @Operation(summary = "Unusual activity found by plain statistics (no AI)")
    public FlagsService.Flags flags(@PathVariable long id) {
        return flags.flags(id);
    }

    @PostMapping("/portfolios/{id}/tax-letter")
    @Operation(summary = "Draft a year-end letter about realised gains and losses (read-only)")
    public TaxLetterService.Letter taxLetter(@PathVariable long id, @Valid @RequestBody(required = false) TaxLetterRequest body) {
        return letters.letter(id, body == null ? null : body.year());
    }

    @PostMapping("/portfolios/{id}/ask")
    @Operation(summary = "Ask a question about this portfolio; answered from its data only (read-only)")
    public AskService.Answer ask(@PathVariable long id, @Valid @RequestBody Question body) {
        return ask.ask(id, body.question());
    }

    @GetMapping("/portfolios/{id}/ai-log")
    @Operation(summary = "The last 50 prompts and answers for this portfolio")
    public List<AiWriter.LogEntry> log(@PathVariable long id) {
        return writer.recent(id, 50);
    }

    @GetMapping("/optimizations/{runId}/explanation")
    @Operation(summary = "The explanation of a proposal: clients see it only once approved")
    public ExplainService.Explanation explanation(@PathVariable long runId) {
        return explain.view(runId);
    }

    @PostMapping("/optimizations/{runId}/explanation")
    @Operation(summary = "Draft a plain-words explanation of a proposal (advisers)")
    public ExplainService.Explanation draft(@PathVariable long runId) {
        return explain.draft(runId);
    }

    @PutMapping("/optimizations/{runId}/explanation")
    @Operation(summary = "Edit the draft explanation (advisers)")
    public ExplainService.Explanation edit(@PathVariable long runId, @Valid @RequestBody EditRequest body) {
        return explain.edit(runId, body.text());
    }

    @PostMapping("/optimizations/{runId}/explanation/approve")
    @Operation(summary = "Approve the draft so the client can see it (approval rights, not the drafter)")
    public ExplainService.Explanation approve(@PathVariable long runId) {
        return explain.approve(runId);
    }
}
