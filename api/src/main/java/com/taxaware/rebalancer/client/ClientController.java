package com.taxaware.rebalancer.client;

import com.taxaware.rebalancer.client.ClientService.Client;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/clients")
@Tag(name = "Clients", description = "The client book: households and their accounts")
public class ClientController {

    private final ClientService service;

    public ClientController(ClientService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(summary = "Households the caller can see, with each account's value and unrealised gain, largest first")
    public List<Client> clients() {
        return service.clients();
    }

    @GetMapping("/{householdId}")
    @Operation(summary = "One household and its accounts")
    public Client client(@PathVariable long householdId) {
        return service.client(householdId);
    }
}
