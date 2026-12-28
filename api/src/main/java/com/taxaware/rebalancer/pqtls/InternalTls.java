package com.taxaware.rebalancer.pqtls;

import java.util.Optional;

/**
 * The internal TLS context, or empty when {@code rebalancer.internal-tls.enabled} is off.
 *
 * <p>A holder rather than a conditional bean: the API image is built with Spring AOT, which fixes
 * the bean graph at build time, so a bean that only exists when a property is set at run time
 * would never be created. The property is read when the context starts instead.
 */
public record InternalTls(Optional<PqTls> context) {

    public PqTls orNull() {
        return context.orElse(null);
    }
}
