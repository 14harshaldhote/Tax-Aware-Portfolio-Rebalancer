package com.taxaware.rebalancer.quant;

/** The quant engine failed or is unreachable. Mapped to HTTP 502 Bad Gateway. */
public class QuantEngineException extends RuntimeException {
    public QuantEngineException(String message) {
        super(message);
    }

    public QuantEngineException(String message, Throwable cause) {
        super(message, cause);
    }
}
