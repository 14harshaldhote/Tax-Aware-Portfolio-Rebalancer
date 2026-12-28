package com.taxaware.rebalancer.tax;

import com.taxaware.rebalancer.signing.SignedRecordService;
import com.taxaware.rebalancer.tax.TaxSummaryService.TaxSummary;
import com.taxaware.rebalancer.tax.TaxSummaryService.WashSaleView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolios/{id}")
@Tag(name = "Tax", description = "Household netting, loss carryforward and wash sales")
public class TaxController {

    private final TaxSummaryService service;
    private final SignedRecordService records;

    public TaxController(TaxSummaryService service, SignedRecordService records) {
        this.service = service;
        this.records = records;
    }

    @GetMapping("/tax-summary")
    @Operation(summary = "Year-by-year netting for this portfolio's household: ST/LT, $3,000 offset, carryforward, est. tax")
    public TaxSummary summary(@PathVariable long id) {
        // A report is built only on records that pass: a trade edited in the database blocks it (409).
        records.requirePortfolioRecords(id);
        return service.summary(id);
    }

    @GetMapping("/wash-sales")
    @Operation(summary = "Wash-sale matches across the household: which loss, which replacement, how much deferred")
    public List<WashSaleView> washSales(@PathVariable long id) {
        return service.washSales(id);
    }
}
