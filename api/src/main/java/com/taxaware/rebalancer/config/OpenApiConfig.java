package com.taxaware.rebalancer.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    OpenAPI rebalancerOpenApi() {
        return new OpenAPI().info(new Info()
                .title("Tax-Aware Portfolio Rebalancer API")
                .version("v1")
                .description("Portfolios, tax lots, harvest opportunities and rebalancing proposals."));
    }
}
