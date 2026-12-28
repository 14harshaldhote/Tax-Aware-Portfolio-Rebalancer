package com.taxaware.rebalancer.signing;

import org.springframework.stereotype.Component;

/** Signs in-process with the key held by {@link RecordKeyring}. */
@Component
public class LocalRecordSigner implements RecordSigner {

    private final RecordKeyring keyring;

    public LocalRecordSigner(RecordKeyring keyring) {
        this.keyring = keyring;
    }

    @Override
    public String keyId() {
        return keyring.currentKeyId();
    }

    @Override
    public String algorithm() {
        return keyring.currentAlgorithm();
    }

    @Override
    public byte[] sign(byte[] payload) {
        return keyring.sign(payload);
    }
}
