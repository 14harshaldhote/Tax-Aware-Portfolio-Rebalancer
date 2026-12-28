package com.taxaware.rebalancer.servicekeys;

import com.taxaware.rebalancer.signing.RecordCrypto;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.util.Base64;

/** Throwaway ML-DSA-65 service keys in a temp folder, laid out as the pki service lays them out. */
final class TestKeys {

    final Path dir;
    final Path keyFile;
    final Path trusted;
    final KeyPair api = RecordCrypto.generate(ServiceKeys.ALGORITHM);
    final KeyPair quant = RecordCrypto.generate(ServiceKeys.ALGORITHM);
    final KeyPair stranger = RecordCrypto.generate(ServiceKeys.ALGORITHM);

    TestKeys() {
        try {
            dir = Files.createTempDirectory("service-keys");
            keyFile = dir.resolve("sign.key");
            trusted = Files.createDirectory(dir.resolve("trusted"));
            Files.writeString(keyFile, pem("PRIVATE KEY", api.getPrivate().getEncoded()));
            Files.writeString(trusted.resolve("api.pub"), pem("PUBLIC KEY", api.getPublic().getEncoded()));
            Files.writeString(trusted.resolve("quant.pub"), pem("PUBLIC KEY", quant.getPublic().getEncoded()));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    ServiceKeysProperties properties() {
        return new ServiceKeysProperties(true, "api", keyFile.toString(), trusted.toString());
    }

    static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
