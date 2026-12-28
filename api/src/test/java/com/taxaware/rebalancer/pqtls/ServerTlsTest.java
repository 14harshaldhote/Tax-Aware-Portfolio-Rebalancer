package com.taxaware.rebalancer.pqtls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.List;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.web.embedded.tomcat.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServer;

/**
 * The API's HTTPS port in a real embedded Tomcat: nginx's view (ML-KEM hybrid, ML-DSA certificate),
 * Prometheus's view (ML-KEM hybrid, ECDSA certificate) and the downgrades it refuses.
 */
class ServerTlsTest {

    private final TestPki.Authority pq = new TestPki.Authority("ML-DSA-65");
    private final TestPki.Authority classical = new TestPki.Authority("EC");
    private WebServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop();
        }
    }

    @Test
    void nginxGetsTheMlDsaCertificateOverTheHybridKeyExchange(@TempDir Path dir) throws Exception {
        int port = start(dir, true);
        Probe p = get(port, pq.pem(), List.of("X25519MLKEM768"), ServerTls.SCHEMES_PQ);
        assertThat(p.body()).contains("pong");
        assertThat(p.certificate()).isEqualTo("ML-DSA-65");
    }

    @Test
    void prometheusGetsTheEcdsaCertificateButStillTheHybridKeyExchange(@TempDir Path dir) throws Exception {
        int port = start(dir, true);
        Probe p = get(port, classical.pem(), List.of("X25519MLKEM768"), List.of("ecdsa_secp256r1_sha256"));
        assertThat(p.body()).contains("pong");
        assertThat(p.certificate()).isEqualTo("SHA256WITHECDSA");
    }

    @Test
    void aClientWithoutTheHybridGroupIsRefused(@TempDir Path dir) throws Exception {
        int port = start(dir, true);
        assertThatThrownBy(() -> get(port, pq.pem(), List.of("x25519", "secp256r1"), ServerTls.SCHEMES_PQ))
                .isInstanceOf(IOException.class);
    }

    @Test
    void withoutTheMetricsCertificateOnlyMlDsaClientsGetIn(@TempDir Path dir) throws Exception {
        int port = start(dir, false);
        assertThat(get(port, pq.pem(), List.of("X25519MLKEM768"), ServerTls.SCHEMES_PQ).body()).contains("pong");
        assertThatThrownBy(() -> get(port, classical.pem(), List.of("X25519MLKEM768"), List.of("ecdsa_secp256r1_sha256")))
                .isInstanceOf(IOException.class);
    }

    @Test
    void theMainCertificateMustBeMlDsa() {
        TestPki.Pem ec = classical.issue("api", "EC");
        assertThatThrownBy(() -> ServerTls.of(List.<String[]>of(new String[] {ec.cert(), ec.key()}), PqTls.DEFAULT_GROUPS))
                .hasMessageContaining("must be ML-DSA");
    }

    // ---------------------------------------------------------------------------------------

    private int start(Path dir, boolean withMetrics) throws IOException {
        TestPki.Pem main = pq.issue("api", "ML-DSA-65");
        TestPki.Pem metrics = classical.issue("api", "EC");
        Files.writeString(dir.resolve("tls.crt"), main.cert());
        Files.writeString(dir.resolve("tls.key"), main.key());
        Files.writeString(dir.resolve("metrics.crt"), metrics.cert());
        Files.writeString(dir.resolve("metrics.key"), metrics.key());
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        ServerTlsProperties props = new ServerTlsProperties(true, port, dir.resolve("tls.crt").toString(),
                dir.resolve("tls.key").toString(), withMetrics ? dir.resolve("metrics.crt").toString() : null,
                withMetrics ? dir.resolve("metrics.key").toString() : null, null);
        TomcatServletWebServerFactory factory = new TomcatServletWebServerFactory(0);
        factory.setAddress(InetAddress.getLoopbackAddress());
        new ServerTlsConfig().postQuantumHttps(props).customize(factory);
        server = factory.getWebServer(ctx -> ctx.addServlet("ping", new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
                resp.getWriter().write("pong " + req.isSecure());
            }
        }).addMapping("/ping"));
        server.start();
        return port;
    }

    private record Probe(String body, String certificate) {
    }

    /** One GET /ping as a client with these groups and signature schemes, trusting caPem. */
    private static Probe get(int port, String caPem, List<String> groups, List<String> schemes) throws Exception {
        Provider bc = TestPki.BC;
        Provider jsse = new BouncyCastleJsseProvider(bc);
        KeyStore trust = KeyStore.getInstance("PKCS12", bc);
        trust.load(null, null);
        CertificateFactory cf = CertificateFactory.getInstance("X.509", bc);
        List<Certificate> cas = PqTls.read(cf, caPem);
        for (int i = 0; i < cas.size(); i++) {
            trust.setCertificateEntry("ca" + i, cas.get(i));
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance("PKIX", jsse);
        tmf.init(trust);
        SSLContext ctx = SSLContext.getInstance("TLSv1.3", jsse);
        ctx.init(null, tmf.getTrustManagers(), new SecureRandom());
        try (SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket(
                new Socket(InetAddress.getLoopbackAddress(), port), "api", port, true)) {
            SSLParameters p = ctx.getDefaultSSLParameters();
            p.setProtocols(new String[] {"TLSv1.3"});
            p.setNamedGroups(groups.toArray(String[]::new));
            p.setSignatureSchemes(schemes.toArray(String[]::new));
            p.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(p);
            s.startHandshake();
            s.getOutputStream().write("GET /ping HTTP/1.1\r\nHost: api\r\nConnection: close\r\n\r\n"
                    .getBytes(StandardCharsets.US_ASCII));
            s.getOutputStream().flush();
            InputStream in = s.getInputStream();
            String body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            String alg = ((java.security.cert.X509Certificate) s.getSession().getPeerCertificates()[0]).getSigAlgName();
            return new Probe(body, alg.toUpperCase(java.util.Locale.ROOT));
        }
    }
}
