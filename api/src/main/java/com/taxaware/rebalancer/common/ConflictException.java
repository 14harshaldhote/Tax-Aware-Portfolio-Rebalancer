package com.taxaware.rebalancer.common;

/** The request was valid when made but the data changed underneath it; the client should refresh. Maps to 409. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
