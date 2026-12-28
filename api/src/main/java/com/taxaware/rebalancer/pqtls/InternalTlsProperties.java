package com.taxaware.rebalancer.pqtls;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rebalancer.internal-tls}: TLS for the links inside the stack. Off by default (tests and
 * local runs without Docker); Compose switches it on and the pki service makes the certificates.
 *
 * @param enabled          use TLS to the quant engine and Redis (Postgres is switched in its JDBC URL)
 * @param caFile           the internal authority's certificate (PEM)
 * @param certFile         this service's certificate (PEM)
 * @param keyFile          this service's private key (PEM, PKCS#8)
 * @param groups           key exchange groups offered, in order; by default only X25519MLKEM768
 * @param signatureSchemes certificate signatures accepted; by default ML-DSA only
 */
@ConfigurationProperties("rebalancer.internal-tls")
public record InternalTlsProperties(boolean enabled, String caFile, String certFile, String keyFile,
        List<String> groups, List<String> signatureSchemes) {

    public List<String> groupsOrDefault() {
        return groups == null || groups.isEmpty() ? PqTls.DEFAULT_GROUPS : groups;
    }

    public List<String> signatureSchemesOrDefault() {
        return signatureSchemes == null || signatureSchemes.isEmpty() ? PqTls.DEFAULT_SIGNATURE_SCHEMES
                : signatureSchemes;
    }
}
