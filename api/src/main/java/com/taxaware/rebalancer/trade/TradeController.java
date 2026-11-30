package com.taxaware.rebalancer.trade;

import com.taxaware.rebalancer.trade.TradeDtos.BuyRequest;
import com.taxaware.rebalancer.trade.TradeDtos.BuyResult;
import com.taxaware.rebalancer.trade.TradeDtos.SellPreview;
import com.taxaware.rebalancer.trade.TradeDtos.SellRequest;
import com.taxaware.rebalancer.trade.TradeDtos.SellResult;
import com.taxaware.rebalancer.trade.TradeDtos.TradeView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/portfolios/{id}/trades")
@Tag(name = "Trades", description = "Buy and sell against the tax-lot ledger")
public class TradeController {

    private final TradeService service;

    public TradeController(TradeService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "Trade history, newest first")
    public List<TradeView> history(@PathVariable long id) {
        return service.history(id);
    }

    @GetMapping("/sell-preview")
    @Operation(summary = "Compare FIFO and HIFO for a sale without executing it")
    public SellPreview preview(@PathVariable long id, @RequestParam long securityId,
                               @RequestParam BigDecimal quantity) {
        return service.previewSell(id, securityId, quantity);
    }

    @PostMapping("/sell")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Sell shares at the latest close; consumes lots by the chosen method")
    public SellResult sell(@PathVariable long id, @Valid @RequestBody SellRequest request) {
        return service.sell(id, request);
    }

    @PostMapping("/buy")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Buy shares at the latest close; creates a new tax lot")
    public BuyResult buy(@PathVariable long id, @Valid @RequestBody BuyRequest request) {
        return service.buy(id, request);
    }
}
