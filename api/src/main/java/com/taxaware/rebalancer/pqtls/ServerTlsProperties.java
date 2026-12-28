package com.taxaware.rebalancer.pqtls;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rebalancer.server-tls}: an HTTPS port on the API for the callers inside the stack (nginx,
 * Prometheus), so no client data crosses the network in plain text. Off by default; Compose turns it
 * on and keeps the plain port on 127.0.0.1 for the container's own health check.
 *
 * @param enabled         open the HTTPS port
 * @param port            the HTTPS port (8443)
 * @param certFile        the API's ML-DSA-65 certificate from the internal authority (what nginx checks)
 * @param keyFile         its private key
 * @param metricsCertFile optional ECDSA certificate for callers that can't check ML-DSA yet
 *                        (Prometheus); the key exchange stays X25519MLKEM768 either way
 * @param metricsKeyFile  its private key
 * @param groups          key exchange groups; by default only X25519MLKEM768
 */
@ConfigurationProperties("rebalancer.server-tls")
public record ServerTlsProperties(boolean enabled, Integer port, String certFile, String keyFile,
        String metricsCertFile, String metricsKeyFile, List<String> groups) {

    public int portOrDefault() {
        return port == null ? 8443 : port;
    }

    public List<String> groupsOrDefault() {
        return groups == null || groups.isEmpty() ? PqTls.DEFAULT_GROUPS : groups;
    }

    public boolean hasMetricsCertificate() {
        return metricsCertFile != null && !metricsCertFile.isBlank();
    }
}
