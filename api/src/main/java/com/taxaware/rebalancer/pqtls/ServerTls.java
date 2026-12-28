package com.taxaware.rebalancer.pqtls;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyManagementException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.KeyManager;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509KeyManager;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.jsse.provider.BouncyCastleJsseProvider;

/**
 * The server side of the API's HTTPS port: Bouncy Castle's TLS (Java 21's own has neither ML-KEM
 * nor ML-DSA), TLS 1.3 only and only the configured groups (by default only X25519MLKEM768).
 *
 * <p>It can hold two certificates. Callers that offer ML-DSA signatures (nginx, OpenSSL 3.5) get
 * the ML-DSA-65 one; callers that can't check ML-DSA yet (Prometheus, written in Go) get the ECDSA
 * one. Either way the key exchange is the post-quantum hybrid, so what crosses the wire can't be
 * recorded now and decrypted later. Only who the server is gets proven classically for those callers.
 */
public final class ServerTls implements org.apache.tomcat.util.net.SSLContext {

    static final List<String> SCHEMES_PQ = List.of("mldsa65", "mldsa87", "mldsa44");
    static final List<String> SCHEMES_WITH_METRICS = List.of("mldsa65", "mldsa87", "mldsa44",
            "ecdsa_secp256r1_sha256", "ecdsa_secp384r1_sha384");

    private final SSLContext context;
    private final X509KeyManager keyManager;
    private final List<String> groups;
    private final List<String> schemes;

    private ServerTls(SSLContext context, X509KeyManager keyManager, List<String> groups, List<String> schemes) {
        this.context = context;
        this.keyManager = keyManager;
        this.groups = List.copyOf(groups);
        this.schemes = List.copyOf(schemes);
    }

    public static ServerTls from(ServerTlsProperties props) {
        try {
            List<String[]> identities = new ArrayList<>();
            identities.add(new String[] {Files.readString(Path.of(props.certFile())), Files.readString(Path.of(props.keyFile()))});
            if (props.hasMetricsCertificate()) {
                identities.add(new String[] {Files.readString(Path.of(props.metricsCertFile())),
                        Files.readString(Path.of(props.metricsKeyFile()))});
            }
            return of(identities, props.groupsOrDefault());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the API's TLS files", e);
        }
    }

    /** Each identity is {certificate chain PEM, private key PEM}; the first must be ML-DSA. */
    static ServerTls of(List<String[]> identities, List<String> groups) {
        try {
            Provider crypto = new BouncyCastleProvider();
            Provider jsse = new BouncyCastleJsseProvider(crypto);
            CertificateFactory certificates = CertificateFactory.getInstance("X.509", crypto);
            KeyStore store = KeyStore.getInstance("PKCS12", crypto);
            store.load(null, null);
            char[] password = "in-memory".toCharArray();
            for (int i = 0; i < identities.size(); i++) {
                List<Certificate> chain = PqTls.read(certificates, identities.get(i)[0]);
                if (chain.isEmpty()) {
                    throw new IllegalArgumentException("No certificate in the API's TLS certificate file");
                }
                X509Certificate leaf = (X509Certificate) chain.get(0);
                String algorithm = leaf.getPublicKey().getAlgorithm();
                if (i == 0 && !algorithm.startsWith("ML-DSA")) {
                    throw new IllegalArgumentException("The API's main TLS certificate must be ML-DSA, not " + algorithm);
                }
                PrivateKey key = KeyFactory.getInstance(algorithm, crypto)
                        .generatePrivate(new PKCS8EncodedKeySpec(PqTls.der(identities.get(i)[1], "PRIVATE KEY")));
                store.setKeyEntry("id" + i, key, password, chain.toArray(Certificate[]::new));
            }
            KeyManagerFactory kmf = KeyManagerFactory.getInstance("PKIX", jsse);
            kmf.init(store, password);
            SSLContext context = SSLContext.getInstance("TLSv1.3", jsse);
            context.init(kmf.getKeyManagers(), null, new SecureRandom());
            X509KeyManager km = (X509KeyManager) kmf.getKeyManagers()[0];
            return new ServerTls(context, km, groups, identities.size() > 1 ? SCHEMES_WITH_METRICS : SCHEMES_PQ);
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException("Cannot set up the API's TLS: " + e.getMessage(), e);
        }
    }

    /** TLS 1.3, the groups and the signatures allowed. */
    public SSLParameters parameters() {
        SSLParameters p = context.getDefaultSSLParameters();
        p.setProtocols(new String[] {"TLSv1.3"});
        p.setNamedGroups(groups.toArray(String[]::new));
        p.setSignatureSchemes(schemes.toArray(String[]::new));
        p.setNeedClientAuth(false);
        return p;
    }

    public List<String> groups() {
        return groups;
    }

    // --- Tomcat's view of it -------------------------------------------------------------------

    @Override
    public void init(KeyManager[] kms, TrustManager[] tms, SecureRandom sr) throws KeyManagementException {
        // Already set up in of(): Tomcat's own key managers are not used.
    }

    @Override
    public void destroy() {
        // Nothing to release.
    }

    @Override
    public SSLSessionContext getServerSessionContext() {
        return context.getServerSessionContext();
    }

    @Override
    public SSLEngine createSSLEngine() {
        SSLEngine engine = context.createSSLEngine();
        engine.setUseClientMode(false);
        engine.setSSLParameters(parameters());
        return engine;
    }

    @Override
    public SSLServerSocketFactory getServerSocketFactory() {
        return context.getServerSocketFactory();
    }

    @Override
    public SSLParameters getSupportedSSLParameters() {
        return context.getSupportedSSLParameters();
    }

    @Override
    public X509Certificate[] getCertificateChain(String alias) {
        return keyManager.getCertificateChain(alias);
    }

    @Override
    public X509Certificate[] getAcceptedIssuers() {
        return new X509Certificate[0];
    }
}
