package com.taxaware.rebalancer.quant;

/** The quant engine failed or is unreachable. Mapped to HTTP 502 Bad Gateway. */
public class QuantEngineException extends RuntimeException {

    /** The engine's HTTP status, or 0 when there was no response. */
    private final int status;

    public QuantEngineException(String message) {
        this(message, 0);
    }

    public QuantEngineException(String message, int status) {
        super(message);
        this.status = status;
    }

    public QuantEngineException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }

    public int status() {
        return status;
    }

    /** 502, 503 and 504 mean "the engine (or a proxy in front of it) is temporarily unhappy": worth one more try. */
    public boolean transientFailure() {
        return status == 502 || status == 503 || status == 504;
    }
}
