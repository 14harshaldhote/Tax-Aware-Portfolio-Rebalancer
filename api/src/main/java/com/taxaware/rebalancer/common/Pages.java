package com.taxaware.rebalancer.common;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.springframework.data.domain.Page;

/** Response envelopes for paged lists (API v2). */
public final class Pages {

    /** Offset paging: fine for short lists a person pages through (portfolios), and gives a total. */
    public record PageResponse<T>(List<T> items, int page, int size, long totalItems, int totalPages) {
        public static <T> PageResponse<T> of(Page<T> p) {
            return new PageResponse<>(p.getContent(), p.getNumber(), p.getSize(), p.getTotalElements(), p.getTotalPages());
        }
    }

    /**
     * Cursor (keyset) paging: for long, growing lists (trades). OFFSET 100000 makes the database read
     * and throw away 100,000 rows; a cursor says "continue after this row", which an index answers
     * directly. Rows added meanwhile don't shift pages either. nextCursor is null on the last page.
     */
    public record CursorPage<T>(List<T> items, String nextCursor) {
    }

    /** Cursors are opaque to clients (base64), so their format can change without breaking anyone. */
    public static String encode(String raw) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public static String decode(String cursor) {
        try {
            return new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new BusinessRuleException("Invalid cursor");
        }
    }

    private Pages() {
    }
}
