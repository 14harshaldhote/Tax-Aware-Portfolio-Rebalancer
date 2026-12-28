package com.taxaware.rebalancer.pqtls;

import io.lettuce.core.SslOptions;
import java.nio.file.Path;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientConfigurationBuilderCustomizer;
import org.springframework.boot.autoconfigure.data.redis.LettuceClientOptionsBuilderCustomizer;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Switches the API's internal links to post-quantum TLS when {@code rebalancer.internal-tls.enabled}. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InternalTlsProperties.class)
@ConditionalOnProperty(name = "rebalancer.internal-tls.enabled", havingValue = "true")
public class InternalTlsConfig {

    private static final Logger log = LoggerFactory.getLogger(InternalTlsConfig.class);

    @Bean
    PqTls internalTls(InternalTlsProperties props) {
        PqTls tls = PqTls.fromPem(Path.of(props.caFile()), Path.of(props.certFile()), Path.of(props.keyFile()),
                props.groupsOrDefault(), props.signatureSchemesOrDefault());
        PqTls.setShared(tls);
        log.info("Internal TLS on: TLS 1.3, groups {}, certificate {} ({})", tls.groups(),
                tls.certificate().getSubjectX500Principal().getName(), tls.certificate().getSigAlgName());
        return tls;
    }

    /** Redis over TLS with the same context: Lettuce takes the provider and the parameters. */
    @Bean
    LettuceClientOptionsBuilderCustomizer internalTlsRedisOptions(PqTls tls) {
        return options -> options.sslOptions(SslOptions.builder()
                .jdkSslProvider()
                .sslContext(b -> b.sslContextProvider(tls.context().getProvider()))
                .keyManager(tls.keyManagerFactory())
                .trustManager(tls.trustManagerFactory())
                .protocols("TLSv1.3")
                .sslParameters(tls::parameters)
                .build());
    }

    @Bean
    LettuceClientConfigurationBuilderCustomizer internalTlsRedisSsl() {
        return builder -> builder.useSsl();
    }
}
