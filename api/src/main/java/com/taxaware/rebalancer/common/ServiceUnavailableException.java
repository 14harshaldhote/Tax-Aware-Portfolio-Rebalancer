package com.taxaware.rebalancer.common;

/** A dependency (e.g. the Redis queue) is down; the client may retry later. Maps to 503. */
public class ServiceUnavailableException extends RuntimeException {
    public ServiceUnavailableException(String message) {
        super(message);
    }
}
