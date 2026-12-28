package com.taxaware.rebalancer.pqtls;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;

/**
 * TLS for the links inside the stack (API to the quant engine, Postgres and Redis), post-quantum
 * on both counts: the key exchange is ML-KEM (X25519MLKEM768) and the certificates are ML-DSA.
 *
 * <p>Java 21's own TLS offers neither, so this uses Bouncy Castle's TLS provider for these
 * connections only. Nothing is registered globally: every other TLS connection the JVM makes keeps
 * using the JDK's provider.
 *
 * <p>Fails closed: TLS 1.3 only, only the listed groups (by default only the hybrid one), only
 * certificates issued by the internal authority, and the server's name must match its
 * certificate. Each side shows a certificate (mutual TLS).
 */
public final class PqTls {

    /** The hybrid key exchange; also what browsers use. */
    public static final List<String> DEFAULT_GROUPS = List.of("X25519MLKEM768");
    /** TLS 1.3 names of the ML-DSA signatures; the internal certificates use ML-DSA-65. */
    public static final List<String> DEFAULT_SIGNATURE_SCHEMES = List.of("mldsa65", "mldsa87", "mldsa44");

    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN ([A-Z ]+)-----([A-Za-z0-9+/=\\s]+)-----END \\1-----");
    private static final char[] STORE_PASSWORD = "in-memory".toCharArray();
    private static volatile PqTls shared;

    private final SSLContext context;
    private final KeyManagerFactory keyManagers;
    private final TrustManagerFactory trustManagers;
    private final List<String> groups;
    private final List<String> signatureSchemes;
    private final X509Certificate certificate;

    private PqTls(SSLContext context, KeyManagerFactory keyManagers, TrustManagerFactory trustManagers,
            List<String> groups, List<String> signatureSchemes, X509Certificate certificate) {
        this.context = context;
        this.keyManagers = keyManagers;
        this.trustManagers = trustManagers;
        this.groups = List.copyOf(groups);
        this.signatureSchemes = List.copyOf(signatureSchemes);
        this.certificate = certificate;
    }

    /** Builds the context from PEM files: the authority's certificate, this side's certificate and key. */
    public static PqTls fromPem(Path caFile, Path certFile, Path keyFile, List<String> groups,
            List<String> signatureSchemes) {
        try {
            return fromPem(Files.readString(caFile), Files.readString(certFile), Files.readString(keyFile),
                    groups, signatureSchemes);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the internal TLS files", e);
        }
    }

    static PqTls fromPem(String caPem, String certPem, String keyPem, List<String> groups,
            List<String> signatureSchemes) {
        if (groups == null || groups.isEmpty()) {
            throw new IllegalArgumentException("At least one TLS group is needed");
        }
        try {
            Provider crypto = new BouncyCastleProvider();
            Provider jsse = new BouncyCastleJsseProvider(crypto);
            CertificateFactory certificates = CertificateFactory.getInstance("X.509", crypto);

            KeyStore trust = KeyStore.getInstance("PKCS12", crypto);
            trust.load(null, null);
            int n = 0;
            for (Certificate ca : read(certificates, caPem)) {
                trust.setCertificateEntry("ca" + n++, ca);
            }
            if (n == 0) {
                throw new IllegalArgumentException("No certificate in the internal CA file");
            }
            TrustManagerFactory tmf = TrustManagerFactory.getInstance("PKIX", jsse);
            tmf.init(trust);

            List<Certificate> chain = read(certificates, certPem);
            if (chain.isEmpty()) {
                throw new IllegalArgumentException("No certificate in the internal TLS certificate file");
            }
            X509Certificate leaf = (X509Certificate) chain.get(0);
            PrivateKey key = KeyFactory.getInstance(leaf.getPublicKey().getAlgorithm(), crypto)
                    .generatePrivate(new PKCS8EncodedKeySpec(der(keyPem, "PRIVATE KEY")));
            KeyStore identity = KeyStore.getInstance("PKCS12", crypto);
            identity.load(null, null);
            identity.setKeyEntry("me", key, STORE_PASSWORD, chain.toArray(Certificate[]::new));
            KeyManagerFactory kmf = KeyManagerFactory.getInstance("PKIX", jsse);
            kmf.init(identity, STORE_PASSWORD);

            SSLContext context = SSLContext.getInstance("TLSv1.3", jsse);
            context.init(kmf.getKeyManagers(), tmf.getTrustManagers(), new SecureRandom());
            return new PqTls(context, kmf, tmf, groups,
                    signatureSchemes == null || signatureSchemes.isEmpty() ? DEFAULT_SIGNATURE_SCHEMES
                            : signatureSchemes, leaf);
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Cannot set up internal TLS: " + e.getMessage(), e);
        }
    }

    /**
     * The instance the Postgres driver uses: it creates its socket factory itself, by class name, so
     * the configuration has to be reachable statically. Set by {@link InternalTlsConfig} at start-up,
     * or from the REBALANCER_INTERNAL_TLS_* environment variables when the driver gets there first.
     */
    public static PqTls shared() {
        PqTls s = shared;
        if (s == null) {
            synchronized (PqTls.class) {
                s = shared;
                if (s == null) {
                    s = fromEnvironment();
                    shared = s;
                }
            }
        }
        return s;
    }

    static void setShared(PqTls tls) {
        shared = tls;
    }

    private static PqTls fromEnvironment() {
        String ca = System.getenv("REBALANCER_INTERNAL_TLS_CA_FILE");
        String cert = System.getenv("REBALANCER_INTERNAL_TLS_CERT_FILE");
        String key = System.getenv("REBALANCER_INTERNAL_TLS_KEY_FILE");
        if (ca == null || cert == null || key == null) {
            throw new IllegalStateException("Internal TLS is not configured (REBALANCER_INTERNAL_TLS_CA_FILE, "
                    + "REBALANCER_INTERNAL_TLS_CERT_FILE, REBALANCER_INTERNAL_TLS_KEY_FILE)");
        }
        return fromPem(Path.of(ca), Path.of(cert), Path.of(key), DEFAULT_GROUPS, DEFAULT_SIGNATURE_SCHEMES);
    }

    /** The provider-specific context; give it to clients that take an SSLContext (Netty, Lettuce). */
    public SSLContext context() {
        return context;
    }

    public KeyManagerFactory keyManagerFactory() {
        return keyManagers;
    }

    public TrustManagerFactory trustManagerFactory() {
        return trustManagers;
    }

    public List<String> groups() {
        return groups;
    }

    public X509Certificate certificate() {
        return certificate;
    }

    /** TLS 1.3, the groups and signatures allowed, and a check of the server's name. */
    public SSLParameters parameters() {
        SSLParameters p = context.getDefaultSSLParameters();
        p.setProtocols(new String[] {"TLSv1.3"});
        p.setNamedGroups(groups.toArray(String[]::new));
        p.setSignatureSchemes(signatureSchemes.toArray(String[]::new));
        p.setEndpointIdentificationAlgorithm("HTTPS");
        return p;
    }

    /** A socket factory whose every socket gets {@link #parameters()}. */
    public SSLSocketFactory socketFactory() {
        return new Configured(context.getSocketFactory(), this, true);
    }

    /**
     * The same, but without unconnected sockets, for {@code HttpsURLConnection}: it then opens a
     * plain socket and layers TLS over it with the host name, which the certificate check needs.
     */
    public SSLSocketFactory layeredSocketFactory() {
        return new Configured(context.getSocketFactory(), this, false);
    }

    private static List<Certificate> read(CertificateFactory factory, String pem) throws GeneralSecurityException {
        List<Certificate> out = new ArrayList<>();
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if ("CERTIFICATE".equals(m.group(1))) {
                Collection<? extends Certificate> c = factory.generateCertificates(
                        new ByteArrayInputStream(Base64.getMimeDecoder().decode(m.group(2))));
                out.addAll(c);
            }
        }
        return out;
    }

    private static byte[] der(String pem, String type) {
        Matcher m = PEM.matcher(pem);
        while (m.find()) {
            if (type.equals(m.group(1))) {
                return Base64.getMimeDecoder().decode(m.group(2).getBytes(StandardCharsets.US_ASCII));
            }
        }
        throw new IllegalArgumentException("No " + type + " block in the internal TLS key file");
    }

    /** Applies the parameters to every socket, including layered ones (HttpsURLConnection uses those). */
    private static final class Configured extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final PqTls tls;
        private final boolean unconnected;

        Configured(SSLSocketFactory delegate, PqTls tls, boolean unconnected) {
            this.delegate = delegate;
            this.tls = tls;
            this.unconnected = unconnected;
        }

        private Socket configure(Socket s) {
            if (s instanceof SSLSocket ssl) {
                ssl.setSSLParameters(tls.parameters());
            }
            return s;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            if (!unconnected) {
                return super.createSocket();   // "not implemented": the caller falls back to a layered socket
            }
            return configure(delegate.createSocket());
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return configure(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configure(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return configure(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configure(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return configure(delegate.createSocket(address, port, localAddress, localPort));
        }
    }
}
