package com.taxaware.rebalancer.servicekeys;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;

/** Throwaway service keys (hybrid ML-DSA-65 + Ed25519 by default) in a temp folder, laid out as the pki service lays them out. */
final class TestKeys {

    final Path dir;
    final Path keyFile;
    final Path trusted;
    final String algorithm;
    final KeyPair api;
    final KeyPair quant;
    final KeyPair stranger;

    TestKeys() {
        this(ServiceKeys.HYBRID);
    }

    TestKeys(String algorithm) {
        this.algorithm = algorithm;
        api = RecordCrypto.generate(algorithm);
        quant = RecordCrypto.generate(algorithm);
        stranger = RecordCrypto.generate(algorithm);
        try {
            dir = Files.createTempDirectory("service-keys");
            keyFile = dir.resolve("sign.key");
            trusted = Files.createDirectory(dir.resolve("trusted"));
            Files.writeString(keyFile, pem("PRIVATE KEY", api.getPrivate()));
            Files.writeString(trusted.resolve("api.pub"), pem("PUBLIC KEY", api.getPublic()));
            Files.writeString(trusted.resolve("quant.pub"), pem("PUBLIC KEY", quant.getPublic()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    ServiceKeysProperties properties() {
        return new ServiceKeysProperties(true, "api", keyFile.toString(), trusted.toString());
    }

    /** One PEM block, or two (ML-DSA-65, then Ed25519) for a hybrid key, as the pki service writes them. */
    static String pem(String type, java.security.Key key) {
        if (key.getAlgorithm().equals(ServiceKeys.HYBRID)) {
            byte[][] parts = RecordCrypto.split(key.getEncoded(), "key");
            return pem(type, parts[0]) + pem(type, parts[1]);
        }
        return pem(type, key.getEncoded());
    }

    static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
