package com.taxaware.rebalancer.signing;

/** A signed record failed its check; the action that needed it is refused (409). */
public class RecordIntegrityException extends RuntimeException {

    public RecordIntegrityException(String message) {
        super(message);
    }
}
