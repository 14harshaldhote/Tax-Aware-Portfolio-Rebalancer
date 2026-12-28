package com.taxaware.rebalancer.pqtls;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openssl.jcajce.JcaPEMWriter;
import org.bouncycastle.openssl.jcajce.JcaPKCS8Generator;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** Throwaway certificate authorities for the TLS tests. */
final class TestPki {

    static final Provider BC = new BouncyCastleProvider();

    private TestPki() {
    }

    record Pem(String cert, String key) { }

    /** A throwaway certificate authority. */
    static final class Authority {
        private final KeyPair keys;
        private final X509Certificate cert;
        private final String sigAlg;

        Authority(String algorithm) {
            this.sigAlg = "EC".equals(algorithm) ? "SHA256withECDSA" : algorithm;
            this.keys = generate(algorithm);
            X500Name name = new X500Name("CN=test CA " + algorithm);
            this.cert = sign(name, name, keys.getPublic(), true, null);
        }

        String pem() {
            return toPem(cert);
        }

        Pem issue(String dns, String algorithm) {
            KeyPair leaf = generate(algorithm);
            X509Certificate c = sign(new X500Name(cert.getSubjectX500Principal().getName()), new X500Name("CN=" + dns),
                    leaf.getPublic(), false, dns);
            return new Pem(toPem(c), toPem(leaf.getPrivate()));
        }

        private X509Certificate sign(X500Name issuer, X500Name subject, java.security.PublicKey key, boolean isCa,
                String dns) {
            try {
                Instant now = Instant.now();
                JcaX509v3CertificateBuilder b = new JcaX509v3CertificateBuilder(issuer,
                        BigInteger.valueOf(now.toEpochMilli()), Date.from(now.minus(1, ChronoUnit.HOURS)),
                        Date.from(now.plus(1, ChronoUnit.DAYS)), subject, key);
                b.addExtension(Extension.basicConstraints, true, new BasicConstraints(isCa));
                if (dns != null) {
                    b.addExtension(Extension.subjectAlternativeName, false,
                            new GeneralNames(new GeneralName(GeneralName.dNSName, dns)));
                }
                PrivateKey signer = keys == null ? null : keys.getPrivate();
                return new JcaX509CertificateConverter().setProvider(BC).getCertificate(
                        b.build(new JcaContentSignerBuilder(sigAlg).setProvider(BC).build(signer)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static KeyPair generate(String algorithm) {
            try {
                KeyPairGenerator g = KeyPairGenerator.getInstance(algorithm, BC);
                if ("EC".equals(algorithm)) {
                    g.initialize(256);
                }
                return g.generateKeyPair();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        private static String toPem(Object o) {
            try {
                StringWriter w = new StringWriter();
                try (JcaPEMWriter pem = new JcaPEMWriter(w)) {
                    pem.writeObject(o instanceof PrivateKey k ? new JcaPKCS8Generator(k, null) : o);
                }
                return w.toString();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
