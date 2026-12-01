package com.taxaware.rebalancer.security;

/** Authenticated, but this role (or the four-eyes rule) does not allow the action. Maps to 403. */
public class ForbiddenException extends RuntimeException {
    public ForbiddenException(String message) {
        super(message);
    }
}
