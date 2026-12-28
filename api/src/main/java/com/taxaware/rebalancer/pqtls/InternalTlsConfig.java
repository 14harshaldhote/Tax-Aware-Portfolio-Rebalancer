package com.taxaware.rebalancer.pqtls;

import io.lettuce.core.SslOptions;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientOptionsBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Switches the API's internal links to post-quantum TLS when {@code rebalancer.internal-tls.enabled}.
 * The beans always exist and read the property when the context starts (see {@link InternalTls}
 * for why: the image is built with Spring AOT, which fixes conditions at build time).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InternalTlsProperties.class)
public class InternalTlsConfig {

    private static final Logger log = LoggerFactory.getLogger(InternalTlsConfig.class);

    @Bean
    InternalTls internalTls(InternalTlsProperties props) {
        if (!props.enabled()) {
            return new InternalTls(Optional.empty());
        }
        PqTls tls = PqTls.fromPem(Path.of(props.caFile()), Path.of(props.certFile()), Path.of(props.keyFile()),
                props.groupsOrDefault(), props.signatureSchemesOrDefault());
        PqTls.setShared(tls);
        log.info("Internal TLS on: TLS 1.3, groups {}, certificate {} ({})", tls.groups(),
                tls.certificate().getSubjectX500Principal().getName(), tls.certificate().getSigAlgName());
        return new InternalTls(Optional.of(tls));
    }

    /** Redis over TLS with the same context: Lettuce takes the provider and the parameters. */
    @Bean
    LettuceClientOptionsBuilderCustomizer internalTlsRedisOptions(InternalTls internal) {
        return options -> internal.context().ifPresent(tls -> options.sslOptions(SslOptions.builder()
                .jdkSslProvider()
                .sslContext(b -> b.sslContextProvider(tls.context().getProvider()))
                .keyManager(tls.keyManagerFactory())
                .trustManager(tls.trustManagerFactory())
                .protocols("TLSv1.3")
                .sslParameters(tls::parameters)
                .build()));
    }

    @Bean
    LettuceClientConfigurationBuilderCustomizer internalTlsRedisSsl(InternalTls internal) {
        return builder -> {
            if (internal.context().isPresent()) {
                builder.useSsl();
            }
        };
    }
}
