package com.taxaware.rebalancer.signing;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Signing keys, all from configuration and never from the database.
 *
 * <ul>
 *   <li>{@code currentKeyId} and {@code privateKey} (PKCS#8, base64): the key new records are signed
 *       with. The private key belongs in a secret store (Azure Key Vault, a Kubernetes secret, a
 *       Docker secret) and reaches the app as an environment variable.</li>
 *   <li>{@code keys}: every public key ever used, by key id, each with its fixed algorithm. Retired
 *       keys stay here so old records keep verifying after a key change.</li>
 *   <li>{@code devKeyFile}: local development only. With no private key configured, a key is made
 *       once and kept in this file so records survive a restart.</li>
 *   <li>{@code requireConfiguredKey}: refuse to start without a configured private key (production).</li>
 * </ul>
 */
@ConfigurationProperties("rebalancer.signing")
public record SigningProperties(String currentKeyId, String privateKey, Map<String, KeySpec> keys, String devKeyFile,
                                boolean requireConfiguredKey) {

    public SigningProperties {
        keys = keys == null ? Map.of() : Map.copyOf(keys);
    }

    /** One public key and the only algorithm it may be used with. */
    public record KeySpec(String algorithm, String publicKey) {
    }
}
