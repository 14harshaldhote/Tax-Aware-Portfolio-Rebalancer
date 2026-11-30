package com.taxaware.rebalancer.quant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.quant.QuantDtos.HarvestScan;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/** Checks the wire contract with the Python engine (snake_case JSON) without starting Python. */
class QuantClientTest {

    MockRestServiceServer server;
    QuantClient client;

    @BeforeEach
    void setUp() {
        QuantJson json = new QuantJson(new ObjectMapper().findAndRegisterModules());
        RestClient.Builder builder = QuantClient.snakeCase(RestClient.builder(), json.mapper()).baseUrl("http://quant");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new QuantClient(builder.build());
    }

    @Test
    void parsesAHarvestScan() {
        server.expect(requestTo("http://quant/harvest/scan"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().json("{\"portfolio_id\": 7}"))
                .andRespond(withSuccess("""
                        {"portfolio_id": 7, "as_of": "2026-11-27", "threshold_pct": 0.05,
                         "total_harvestable_loss": -1000.0, "total_tax_saved": 370.0,
                         "opportunities": [{"security_id": 41, "ticker": "XOM", "sector": "Energy", "price": 90.0,
                           "total_loss": -1000.0, "tax_saved": 370.0, "wash_sale_blocked": false,
                           "wash_sale_reason": null,
                           "lots": [{"lot_id": 3, "acquired_on": "2026-01-05", "open_qty": 100, "cost_basis": 100,
                                     "loss": -1000.0, "loss_pct": -0.1, "term": "ST", "tax_saved": 370.0}],
                           "replacements": [{"security_id": 42, "ticker": "CVX", "correlation": 0.81}]}]}
                        """, MediaType.APPLICATION_JSON));

        HarvestScan scan = client.harvestScan(7);

        assertThat(scan.opportunities()).hasSize(1);
        assertThat(scan.opportunities().getFirst().replacements().getFirst().ticker()).isEqualTo("CVX");
        assertThat(scan.opportunities().getFirst().lots().getFirst().term()).isEqualTo("ST");
        assertThat(scan.totalTaxSaved()).isEqualByComparingTo("370");
        server.verify();
    }

    @Test
    void mapsA404ToNotFound() {
        server.expect(requestTo("http://quant/harvest/scan")).andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> client.harvestScan(99)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void mapsServerErrorsToQuantEngineException() {
        server.expect(requestTo("http://quant/risk/tracking-error")).andRespond(withServerError());
        assertThatThrownBy(() -> client.trackingError(1, null)).isInstanceOf(QuantEngineException.class);
    }
}
