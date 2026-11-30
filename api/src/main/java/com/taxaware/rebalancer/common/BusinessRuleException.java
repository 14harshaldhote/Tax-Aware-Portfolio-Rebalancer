package com.taxaware.rebalancer.common;

/** The request is well-formed but breaks a business rule (e.g. selling more than you own). HTTP 422. */
public class BusinessRuleException extends RuntimeException {
    public BusinessRuleException(String message) {
        super(message);
    }
}
