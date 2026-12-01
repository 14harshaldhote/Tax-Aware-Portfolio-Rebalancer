package com.taxaware.rebalancer.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Idempotency keys for POSTs, so a retried request can never trade twice.
 *
 * <p>The client makes up a key per logical action (a UUID) and sends it as {@code Idempotency-Key}.
 * If the network drops the response and the client retries with the same key, it gets the first
 * response back (with {@code Idempotent-Replayed: true}) and nothing runs again.
 * <ul>
 *   <li>The key is claimed with INSERT ... ON CONFLICT DO NOTHING: of two simultaneous retries
 *       exactly one inserts and runs; the other gets 409 while the first is still in progress.</li>
 *   <li>Keys are per user and tied to a hash of method, path and body: the same key on a different
 *       request is a client bug and gets 422.</li>
 *   <li>A 5xx is not stored, so the client may retry it; a 4xx is stored (retrying won't fix it).</li>
 *   <li>Keys are kept 24 hours.</li>
 * </ul>
 * Runs inside the security chain, after authentication, so requests are keyed by the caller.
 */
public class IdempotencyFilter extends OncePerRequestFilter {

    static final String HEADER = "Idempotency-Key";
    private static final Logger log = LoggerFactory.getLogger(IdempotencyFilter.class);

    private final JdbcTemplate jdbc;

    public IdempotencyFilter(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || request.getHeader(HEADER) == null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        var user = CurrentUser.find();
        String key = request.getHeader(HEADER).strip();
        if (user.isEmpty()) {
            chain.doFilter(request, response);
            return;
        }
        if (key.isEmpty() || key.length() > 100) {
            problem(response, 400, "Idempotency-Key must be 1 to 100 characters");
            return;
        }
        long userId = user.get().id();
        CachedBodyRequest cached = new CachedBodyRequest(request);
        String hash = TokenService.sha256(request.getMethod() + " " + request.getRequestURI() + "\n"
                + new String(cached.body, StandardCharsets.UTF_8));

        jdbc.update("DELETE FROM idempotency_key WHERE user_id = ? AND idem_key = ? AND created_at < now() - interval '24 hours'",
                userId, key);
        int claimed = jdbc.update("""
                INSERT INTO idempotency_key (user_id, idem_key, request_hash, status) VALUES (?, ?, ?, 'IN_PROGRESS')
                ON CONFLICT DO NOTHING
                """, userId, key, hash);
        if (claimed == 0) {
            replayOrRefuse(response, userId, key, hash);
            return;
        }

        ContentCachingResponseWrapper wrapped = new ContentCachingResponseWrapper(response);
        boolean stored = false;
        try {
            chain.doFilter(cached, wrapped);
            if (wrapped.getStatus() < 500) {
                jdbc.update("""
                        UPDATE idempotency_key SET status = 'DONE', response_status = ?, response_body = ?
                        WHERE user_id = ? AND idem_key = ?
                        """, wrapped.getStatus(), new String(wrapped.getContentAsByteArray(), StandardCharsets.UTF_8),
                        userId, key);
                stored = true;
            }
        } finally {
            if (!stored) {
                // Server error or exception: forget the key so a retry can run.
                jdbc.update("DELETE FROM idempotency_key WHERE user_id = ? AND idem_key = ?", userId, key);
            }
            wrapped.copyBodyToResponse();
        }
    }

    private void replayOrRefuse(HttpServletResponse response, long userId, String key, String hash) throws IOException {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT request_hash, status, response_status, response_body FROM idempotency_key WHERE user_id = ? AND idem_key = ?",
                userId, key);
        if (rows.isEmpty()) {
            // Finished with a 5xx and deleted between our insert and select: let the client retry.
            problem(response, 409, "A request with this Idempotency-Key just failed; retry it");
            return;
        }
        Map<String, Object> row = rows.getFirst();
        if (!hash.equals(row.get("request_hash"))) {
            problem(response, 422, "This Idempotency-Key was already used for a different request");
        } else if ("IN_PROGRESS".equals(row.get("status"))) {
            problem(response, 409, "A request with this Idempotency-Key is still being processed");
        } else {
            log.info("Replaying idempotent response for user {} key {}", userId, key);
            response.setStatus(((Number) row.get("response_status")).intValue());
            response.setHeader("Idempotent-Replayed", "true");
            String body = (String) row.get("response_body");
            if (body != null && !body.isEmpty()) {
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding("UTF-8");
                response.getWriter().write(body);
            }
        }
    }

    private static void problem(HttpServletResponse response, int status, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"title\":\"Idempotency\",\"status\":" + status + ",\"detail\":\""
                + detail.replace("\"", "'") + "\"}");
    }

    /** Reads the body once so it can be both hashed and passed on. */
    private static final class CachedBodyRequest extends HttpServletRequestWrapper {
        final byte[] body;

        CachedBodyRequest(HttpServletRequest request) throws IOException {
            super(request);
            this.body = request.getInputStream().readAllBytes();
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream in = new ByteArrayInputStream(body);
            return new ServletInputStream() {
                @Override public boolean isFinished() { return in.available() == 0; }
                @Override public boolean isReady() { return true; }
                @Override public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
                @Override public int read() { return in.read(); }
                @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }

    @Configuration
    static class Setup {

        @Bean
        IdempotencyFilter idempotencyFilter(JdbcTemplate jdbc) {
            return new IdempotencyFilter(jdbc);
        }

        /** Only inside the security chain; stop Spring Boot also registering it as a plain servlet filter. */
        @Bean
        FilterRegistrationBean<IdempotencyFilter> idempotencyFilterRegistration(IdempotencyFilter filter) {
            FilterRegistrationBean<IdempotencyFilter> registration = new FilterRegistrationBean<>(filter);
            registration.setEnabled(false);
            return registration;
        }
    }

    @Component
    static class Cleanup {
        private final JdbcTemplate jdbc;

        Cleanup(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Scheduled(fixedDelayString = "PT1H", initialDelayString = "PT5M")
        void purge() {
            int n = jdbc.update("DELETE FROM idempotency_key WHERE created_at < now() - interval '24 hours'");
            if (n > 0) {
                log.info("Purged {} expired idempotency keys", n);
            }
        }
    }
}
