package com.taxaware.rebalancer.servicekeys;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The API's ML-DSA key for signing queue messages, and the services' public keys (the pki service
 * makes both). Off by default: with it on, every queue message must be signed by the service that
 * sends it and every optimisation result must be signed by the quant engine.
 *
 * @param enabled    sign and check messages and results
 * @param keyId      this service's key id (the name of its public key in trustedDir)
 * @param keyFile    PEM PKCS#8 ML-DSA-65 private key
 * @param trustedDir folder of PEM public keys named {@code <key id>.pub}
 */
@ConfigurationProperties("rebalancer.service-keys")
public record ServiceKeysProperties(boolean enabled, String keyId, String keyFile, String trustedDir) {

    public ServiceKeysProperties {
        keyId = keyId == null || keyId.isBlank() ? "api" : keyId;
    }
}
