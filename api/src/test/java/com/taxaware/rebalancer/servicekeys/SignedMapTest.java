package com.taxaware.rebalancer.servicekeys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SignedMapTest {

    /** The same vector is in quant/tests/test_signing.py: both sides must make identical bytes. */
    static final String VECTOR = "v1;1:a,1:1,4:kind,3:x:y,6:run_id,0:,5:\u00e9t\u00e9,2:ok,";

    @Test
    void encodesInSortedOrderWithByteLengths() {
        byte[] encoded = SignedMap.encode(Map.of("run_id", "", "kind", "x:y", "a", "1", "\u00e9t\u00e9", "ok"));
        assertThat(new String(encoded, StandardCharsets.UTF_8)).isEqualTo(VECTOR);
    }

    @Test
    void decodesWhatItEncodes() {
        Map<String, String> in = Map.of("result", "{\"a\": [1, 2]}", "x", ",:,", "empty", "");
        assertThat(SignedMap.decode(SignedMap.encode(in))).isEqualTo(in);
    }

    @Test
    void refusesBytesThatAreNotAnEncoding() {
        assertThatThrownBy(() -> SignedMap.decode("v2;1:a,1:b,".getBytes())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignedMap.decode("v1;5:a,1:b,".getBytes())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignedMap.decode("v1;1:a,".getBytes())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SignedMap.decode("v1;-1:a,".getBytes())).isInstanceOf(IllegalArgumentException.class);
    }
}
