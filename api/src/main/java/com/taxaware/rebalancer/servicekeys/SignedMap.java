package com.taxaware.rebalancer.servicekeys;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The bytes that are signed for a flat string map, the same as {@code encode} in the quant engine's
 * app/signing.py: {@code "v1;"}, then for each key in sorted order {@code len:key,len:value,}, with
 * lengths in UTF-8 bytes. Lengths make it unambiguous: no value can be made to look like another field.
 */
public final class SignedMap {

    private static final byte[] VERSION = "v1;".getBytes(StandardCharsets.US_ASCII);

    private SignedMap() {
    }

    public static byte[] encode(Map<String, String> fields) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(VERSION);
        new TreeMap<>(fields).forEach((k, v) -> {
            item(out, k);
            item(out, v == null ? "" : v);
        });
        return out.toByteArray();
    }

    /** The map back from its bytes; throws IllegalArgumentException if they are not an encoding. */
    public static Map<String, String> decode(byte[] data) {
        if (data.length < VERSION.length || !new String(data, 0, VERSION.length, StandardCharsets.US_ASCII).equals("v1;")) {
            throw new IllegalArgumentException("Unknown encoding");
        }
        Map<String, String> out = new LinkedHashMap<>();
        int i = VERSION.length;
        String pending = null;
        while (i < data.length) {
            int colon = i;
            while (colon < data.length && data[colon] != ':') {
                colon++;
            }
            if (colon == i || colon >= data.length || colon - i > 10) {
                throw new IllegalArgumentException("Bad length");
            }
            long n;
            try {
                n = Long.parseLong(new String(data, i, colon - i, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Bad length", e);
            }
            long end = colon + 1 + n;
            if (n < 0 || end >= data.length || data[(int) end] != ',') {
                throw new IllegalArgumentException("Bad length");
            }
            String value = new String(data, colon + 1, (int) n, StandardCharsets.UTF_8);
            if (pending == null) {
                pending = value;
            } else {
                out.put(pending, value);
                pending = null;
            }
            i = (int) end + 1;
        }
        if (pending != null) {
            throw new IllegalArgumentException("Odd number of items");
        }
        return out;
    }

    private static void item(ByteArrayOutputStream out, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        out.writeBytes(Integer.toString(b.length).getBytes(StandardCharsets.US_ASCII));
        out.write(':');
        out.writeBytes(b);
        out.write(',');
    }
}
