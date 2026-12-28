package com.taxaware.rebalancer.pqtls;

import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.apache.tomcat.util.net.SSLHostConfig;
import org.apache.tomcat.util.net.SSLHostConfigCertificate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Adds the post-quantum HTTPS port ({@link ServerTls}) when {@code rebalancer.server-tls.enabled}.
 * The bean always exists and reads the property at start-up: the image is built with Spring AOT,
 * which fixes conditions at build time (see {@link InternalTls}).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ServerTlsProperties.class)
public class ServerTlsConfig {

    private static final Logger log = LoggerFactory.getLogger(ServerTlsConfig.class);
    /** Names both JSSE providers know; Tomcat checks the list against the JDK's before passing it on. */
    static final String TLS13_CIPHERS = "TLS_AES_256_GCM_SHA384:TLS_AES_128_GCM_SHA256:TLS_CHACHA20_POLY1305_SHA256";

    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> postQuantumHttps(ServerTlsProperties props) {
        return factory -> {
            if (!props.enabled()) {
                return;
            }
            ServerTls tls = ServerTls.from(props);
            Connector connector = new Connector(Http11NioProtocol.class.getName());
            connector.setPort(props.portOrDefault());
            connector.setScheme("https");
            connector.setSecure(true);
            Http11NioProtocol protocol = (Http11NioProtocol) connector.getProtocolHandler();
            protocol.setSSLEnabled(true);
            SSLHostConfig host = new SSLHostConfig();
            host.setProtocols("TLSv1.3");
            host.setCiphers(TLS13_CIPHERS);
            // Tomcat sets the engine's groups from this list (on Java 20+), over what ServerTls set.
            host.setGroups(String.join(":", tls.groups()));
            SSLHostConfigCertificate certificate = new SSLHostConfigCertificate(host, SSLHostConfigCertificate.Type.UNDEFINED);
            certificate.setSslContext(tls);
            host.addCertificate(certificate);
            connector.addSslHostConfig(host);
            factory.addAdditionalTomcatConnectors(connector);
            log.info("Post-quantum HTTPS on port {}: TLS 1.3, groups {}{}", props.portOrDefault(), tls.groups(),
                    props.hasMetricsCertificate() ? ", ML-DSA certificate plus an ECDSA one for Prometheus" : "");
        };
    }
}
