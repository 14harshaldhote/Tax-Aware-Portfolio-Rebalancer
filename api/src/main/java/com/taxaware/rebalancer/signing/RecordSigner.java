package com.taxaware.rebalancer.signing;

/**
 * Signs record payloads. The only implementation signs in this process ({@link LocalRecordSigner}).
 *
 * <p>This is the seam for the next step: someone who takes over the API server can sign whatever they
 * like with the key it holds. Moving signing into a small separate service (its own host, its own
 * key, a rate limit and its own log of what it signed) limits that damage; only this class changes.
 */
public interface RecordSigner {

    /** The key id new records are signed with; written into the payload before signing. */
    String keyId();

    /** The algorithm configured for {@link #keyId()}. */
    String algorithm();

    /** Signs the exact bytes; throws if signing is unavailable (the record is then kept as PENDING). */
    byte[] sign(byte[] payload);
}
