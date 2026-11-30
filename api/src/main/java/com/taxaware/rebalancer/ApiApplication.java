package com.taxaware.rebalancer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Ledger and orchestration service. Owns everything that changes money or lots:
 * tax lots, trades, lot closures and wash-sale enforcement. Maths lives in the Python quant engine.
 */
@SpringBootApplication
public class ApiApplication {
    public static void main(String[] args) {
        SpringApplication.run(ApiApplication.class, args);
    }
}
