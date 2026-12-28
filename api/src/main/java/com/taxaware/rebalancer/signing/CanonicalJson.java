package com.taxaware.rebalancer.signing;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One byte-exact JSON form for a record, so "the same facts" always means "the same bytes".
 *
 * <p>Keys are sorted. Decimals are written as plain strings without trailing zeros ({@code 150.000000}
 * and {@code 150} are the same price), timestamps as UTC to the microsecond (what Postgres keeps), and
 * nulls are kept so a field that disappears is noticed. The signed bytes are stored as they are; this
 * form is only rebuilt to compare a record with the rows it describes.
 */
public final class CanonicalJson {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private CanonicalJson() {
    }

    public static byte[] write(Map<String, ?> value) {
        try {
            return MAPPER.writeValueAsBytes(normalise(value));
        } catch (IOException e) {
            throw new IllegalStateException("Could not write a record", e);
        }
    }

    public static Map<String, Object> read(byte[] bytes) {
        try {
            return MAPPER.readValue(bytes, new TypeReference<TreeMap<String, Object>>() { });
        } catch (IOException e) {
            throw new IllegalArgumentException("Not a record", e);
        }
    }

    /** Converts values to their canonical form, recursively. */
    static Object normalise(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> out = new TreeMap<>();
            map.forEach((k, v) -> out.put(String.valueOf(k), normalise(v)));
            return out;
        }
        if (value instanceof List<?> list) {
            List<Object> out = new ArrayList<>(list.size());
            list.forEach(v -> out.add(normalise(v)));
            return out;
        }
        if (value instanceof BigDecimal d) {
            return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
        }
        if (value instanceof OffsetDateTime t) {
            return t.withOffsetSameInstant(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS).toString();
        }
        if (value instanceof java.sql.Timestamp t) {
            return normalise(t.toInstant().atOffset(ZoneOffset.UTC));
        }
        if (value instanceof LocalDate || value instanceof java.sql.Date || value instanceof Enum<?>) {
            return value.toString();
        }
        if (value instanceof Integer i) {
            return i.longValue();
        }
        return value;
    }
}
