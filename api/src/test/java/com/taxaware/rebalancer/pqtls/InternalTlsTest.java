package com.taxaware.rebalancer.pqtls;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.security.Provider;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import com.taxaware.rebalancer.quant.QuantClient;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Test;

/**
 * The internal links: mutual TLS 1.3 with the ML-KEM hybrid and ML-DSA certificates, failing
 * closed on every downgrade. A Bouncy Castle server stands in for the quant engine, Postgres and
 * Redis (in Compose those run OpenSSL 3.5; ops/tls/check-quantum-safe-tls.sh probes them there).
 */
class InternalTlsTest {

    private static final Provider BC = new BouncyCastleProvider();

    private final TestPki.Authority ca = new TestPki.Authority("ML-DSA-65");
    private final TestPki.Pem server = ca.issue("quant", "ML-DSA-65");
    private final TestPki.Pem client = ca.issue("api", "ML-DSA-65");

    @Test
    void mutualTlsWithMlKemAndMlDsaCertificatesConnects() throws Exception {
        PqTls serverTls = tls(ca, server, List.of("X25519MLKEM768"));
        assertThat(talk(serverTls, tls(ca, client, PqTls.DEFAULT_GROUPS), "quant")).isEqualTo("pong");
        assertThat(serverTls.certificate().getSigAlgName()).isEqualTo("ML-DSA-65");
    }

    @Test
    void aServerWithoutTheHybridGroupIsRefused() {
        PqTls classicalOnly = tls(ca, server, List.of("x25519", "secp256r1"));
        assertThatThrownBy(() -> talk(classicalOnly, tls(ca, client, PqTls.DEFAULT_GROUPS), "quant"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void aClassicalServerCertificateIsRefused() {
        TestPki.Authority classical = new TestPki.Authority("EC");
        TestPki.Pem ecServer = classical.issue("quant", "EC");
        // The client trusts this authority too; only the certificate's signature is classical.
        PqTls serverTls = tls(classical, ecServer, List.of("X25519MLKEM768"));
        PqTls clientTls = PqTls.fromPem(classical.pem() + ca.pem(), client.cert(), client.key(),
                PqTls.DEFAULT_GROUPS, PqTls.DEFAULT_SIGNATURE_SCHEMES);
        assertThatThrownBy(() -> talk(serverTls, clientTls, "quant")).isInstanceOf(IOException.class);
    }

    @Test
    void aCertificateFromAnotherAuthorityIsRefused() {
        TestPki.Authority other = new TestPki.Authority("ML-DSA-65");
        PqTls impostor = tls(other, other.issue("quant", "ML-DSA-65"), List.of("X25519MLKEM768"));
        assertThatThrownBy(() -> talk(impostor, tls(ca, client, PqTls.DEFAULT_GROUPS), "quant"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void theServersNameMustMatchItsCertificate() {
        PqTls serverTls = tls(ca, server, List.of("X25519MLKEM768"));
        // "quant"'s certificate presented when the client asked for "redis".
        assertThatThrownBy(() -> talk(serverTls, tls(ca, client, PqTls.DEFAULT_GROUPS), "redis"))
                .isInstanceOf(IOException.class);
    }

    @Test
    void theServerRefusesAClientWithoutACertificateFromTheAuthority() {
        PqTls serverTls = tls(ca, server, List.of("X25519MLKEM768"));
        TestPki.Authority other = new TestPki.Authority("ML-DSA-65");
        TestPki.Pem stranger = other.issue("api", "ML-DSA-65");
        PqTls strangerTls = PqTls.fromPem(ca.pem(), stranger.cert(), stranger.key(), PqTls.DEFAULT_GROUPS,
                PqTls.DEFAULT_SIGNATURE_SCHEMES);
        assertThatThrownBy(() -> talk(serverTls, strangerTls, "quant")).isInstanceOf(Exception.class);
    }

    @Test
    void theParametersAreTls13TheHybridAndMlDsaOnly() {
        SSLParameters p = tls(ca, client, PqTls.DEFAULT_GROUPS).parameters();
        assertThat(p.getProtocols()).containsExactly("TLSv1.3");
        assertThat(p.getNamedGroups()).containsExactly("X25519MLKEM768");
        assertThat(p.getSignatureSchemes()).containsExactly("mldsa65", "mldsa87", "mldsa44");
        assertThat(p.getEndpointIdentificationAlgorithm()).isEqualTo("HTTPS");
    }

    @Test
    void badSettingsStopTheStart() {
        assertThatThrownBy(() -> PqTls.fromPem(ca.pem(), client.cert(), client.key(), List.of(),
                PqTls.DEFAULT_SIGNATURE_SCHEMES)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PqTls.fromPem("", client.cert(), client.key(), PqTls.DEFAULT_GROUPS,
                PqTls.DEFAULT_SIGNATURE_SCHEMES)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PqTls.fromPem(ca.pem(), client.cert(), "nothing here", PqTls.DEFAULT_GROUPS,
                PqTls.DEFAULT_SIGNATURE_SCHEMES)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QuantClient.requestFactory(tls(ca, client, PqTls.DEFAULT_GROUPS),
                "http://quant:8000", java.time.Duration.ofSeconds(5)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("https://");
    }

    @Test
    void theQuantClientSpeaksHttpOverIt() throws Exception {
        TestPki.Pem localhost = ca.issue("localhost", "ML-DSA-65");
        PqTls serverTls = tls(ca, localhost, List.of("X25519MLKEM768"));
        try (SSLServerSocket listener = listen(serverTls)) {
            CompletableFuture<Void> served = CompletableFuture.runAsync(() -> {
                try (SSLSocket s = (SSLSocket) listener.accept()) {
                    java.io.BufferedReader in = new java.io.BufferedReader(
                            new java.io.InputStreamReader(s.getInputStream()));
                    String line;
                    while ((line = in.readLine()) != null && !line.isEmpty()) {
                        // read the request head
                    }
                    s.getOutputStream().write(
                            "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".getBytes());
                    s.getOutputStream().flush();
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            });
            var factory = QuantClient.requestFactory(tls(ca, client, PqTls.DEFAULT_GROUPS),
                    "https://localhost:" + listener.getLocalPort(), java.time.Duration.ofSeconds(5));
            try (var response = factory.createRequest(
                    java.net.URI.create("https://localhost:" + listener.getLocalPort() + "/health"),
                    org.springframework.http.HttpMethod.GET).execute()) {
                assertThat(response.getStatusCode().value()).isEqualTo(200);
                assertThat(new String(response.getBody().readAllBytes())).isEqualTo("ok");
            }
            served.get(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void thePostgresFactoryAppliesTheSameParameters() throws Exception {
        PqTls.setShared(tls(ca, client, PqTls.DEFAULT_GROUPS));
        try (SSLSocket s = (SSLSocket) new PostgresSocketFactory().createSocket()) {
            assertThat(s.getSSLParameters().getNamedGroups()).containsExactly("X25519MLKEM768");
            assertThat(s.getSSLParameters().getProtocols()).containsExactly("TLSv1.3");
        } finally {
            PqTls.setShared(null);
        }
    }

    // ---------------------------------------------------------------------------------------

    private static PqTls tls(TestPki.Authority ca, TestPki.Pem me, List<String> groups) {
        return PqTls.fromPem(ca.pem(), me.cert(), me.key(), groups, PqTls.DEFAULT_SIGNATURE_SCHEMES);
    }

    /** One ping over a fresh connection; the server requires a client certificate. */
    private static String talk(PqTls serverTls, PqTls clientTls, String hostname) throws Exception {
        try (SSLServerSocket listener = listen(serverTls)) {
            CompletableFuture<String> served = serve(listener);
            // Connect to 127.0.0.1 but check the certificate against `hostname`, as Compose's DNS would.
            try (SSLSocket s = (SSLSocket) clientTls.socketFactory().createSocket(
                    new java.net.Socket(InetAddress.getLoopbackAddress(), listener.getLocalPort()),
                    hostname, listener.getLocalPort(), true)) {
                s.startHandshake();
                s.getOutputStream().write("ping".getBytes());
                s.getOutputStream().flush();
                byte[] answer = s.getInputStream().readNBytes(4);
                served.get(10, TimeUnit.SECONDS);
                return new String(answer);
            }
        }
    }

    private static SSLServerSocket listen(PqTls tls) throws IOException {
        SSLServerSocket listener = (SSLServerSocket) tls.context().getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        SSLParameters p = tls.parameters();
        p.setEndpointIdentificationAlgorithm(null);
        p.setNeedClientAuth(true);
        listener.setSSLParameters(p);
        return listener;
    }

    private static CompletableFuture<String> serve(SSLServerSocket listener) {
        return CompletableFuture.supplyAsync(() -> {
            try (SSLSocket s = (SSLSocket) listener.accept()) {
                InputStream in = s.getInputStream();
                OutputStream out = s.getOutputStream();
                in.readNBytes(4);
                out.write("pong".getBytes());
                out.flush();
                return "served";
            } catch (IOException e) {
                return "refused";
            }
        });
    }
}
