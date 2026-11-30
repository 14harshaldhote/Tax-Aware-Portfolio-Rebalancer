package com.taxaware.rebalancer.instrument;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/securities")
@Tag(name = "Securities", description = "The investable universe")
public class InstrumentController {

    private final InstrumentRepository repository;

    public InstrumentController(InstrumentRepository repository) {
        this.repository = repository;
    }

    public record InstrumentDto(Long id, String ticker, String name, String sector, String washSaleGroup) {
        static InstrumentDto from(Instrument i) {
            return new InstrumentDto(i.getId(), i.getTicker(), i.getName(), i.getSector(), i.getWashSaleGroup());
        }
    }

    @GetMapping
    @Operation(summary = "List every security in the universe, sorted by ticker")
    public List<InstrumentDto> list() {
        return repository.findAllByOrderByTickerAsc().stream().map(InstrumentDto::from).toList();
    }
}
