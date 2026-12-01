package com.taxaware.rebalancer.portfolio;

import com.taxaware.rebalancer.common.BusinessRuleException;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.common.Pages;
import com.taxaware.rebalancer.common.Pages.CursorPage;
import com.taxaware.rebalancer.common.Pages.PageResponse;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import com.taxaware.rebalancer.trade.Trade;
import com.taxaware.rebalancer.trade.TradeDtos.TradeView;
import com.taxaware.rebalancer.trade.TradeRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * API v2: the same resources, with paged lists.
 *
 * <p>Versioning policy: a change that would break an existing client (here: a bare JSON array
 * becoming an envelope) gets a new version path; v1 keeps working unchanged until clients move.
 * Additive changes (a new field, a new endpoint) stay in the current version.
 */
@RestController
@RequestMapping("/api/v2/portfolios")
@Tag(name = "Portfolios v2", description = "Paged portfolio and trade lists")
public class PortfolioV2Controller {

    private final PortfolioService portfolios;
    private final PortfolioRepository repository;
    private final TradeRepository trades;

    public PortfolioV2Controller(PortfolioService portfolios, PortfolioRepository repository, TradeRepository trades) {
        this.portfolios = portfolios;
        this.repository = repository;
        this.trades = trades;
    }

    @GetMapping
    @Operation(summary = "The caller's portfolios, one page at a time (offset paging, with a total)")
    public PageResponse<PortfolioSummary> list(@RequestParam(defaultValue = "0") @Min(0) int page,
                                               @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.of(portfolios.page(page, size));
    }

    @GetMapping("/{id}/trades")
    @Transactional(readOnly = true)
    @Operation(summary = "Trade history, newest first (cursor paging: pass nextCursor back as cursor)")
    public CursorPage<TradeView> trades(@PathVariable long id, @RequestParam(required = false) String cursor,
                                        @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        if (!repository.existsById(id)) {
            throw new NotFoundException("Portfolio " + id + " not found");
        }
        // One extra row tells us whether there is a next page without a COUNT(*).
        PageRequest page = PageRequest.of(0, limit + 1);
        List<Trade> rows;
        if (cursor == null || cursor.isBlank()) {
            rows = trades.findPage(id, page);
        } else {
            String[] parts = Pages.decode(cursor).split("\\|");
            if (parts.length != 2) {
                throw new BusinessRuleException("Invalid cursor");
            }
            LocalDate date;
            long after;
            try {
                date = LocalDate.parse(parts[0]);
                after = Long.parseLong(parts[1]);
            } catch (RuntimeException e) {
                throw new BusinessRuleException("Invalid cursor");
            }
            rows = trades.findPageAfter(id, date, after, page);
        }
        boolean more = rows.size() > limit;
        List<Trade> shown = more ? rows.subList(0, limit) : rows;
        String next = null;
        if (more) {
            Trade last = shown.getLast();
            next = Pages.encode(last.getTradeDate() + "|" + last.getId());
        }
        return new CursorPage<>(shown.stream().map(TradeView::from).toList(), next);
    }
}
