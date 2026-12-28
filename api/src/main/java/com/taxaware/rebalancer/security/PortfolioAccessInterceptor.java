package com.taxaware.rebalancer.security;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.security.Role.Permission;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Authorisation in one place, for every portfolio and run endpoint, in two steps:
 * <ol>
 *   <li><b>Scope</b>: is the caller a member of this portfolio (or an admin)? If not, 404, so ids
 *       can't be probed for existence.</li>
 *   <li><b>Permission</b>: does one of the caller's roles (from the JWT) allow this kind of call?
 *       Reads need VIEW, approve/reject need APPROVE, any other change needs TRADE. If not, 403.</li>
 * </ol>
 * Every portfolio endpoint lives under /api/v{n}/portfolios/{id} and every run under
 * /api/v1/optimizations/{runId}, so new endpoints are covered without having to remember.
 */
@Component
public class PortfolioAccessInterceptor implements HandlerInterceptor {

    private static final Pattern PORTFOLIO = Pattern.compile("^/api/v\\d+/portfolios/(\\d+)(/.*)?$");
    private static final Pattern RUN = Pattern.compile("^/api/v1/optimizations/(\\d+)(/.*)?$");
    /** POSTs that compute something but change nothing. */
    private static final List<String> READ_ONLY_POSTS = List.of("/transition-plan", "/tax-letter", "/ask");

    private final JdbcTemplate jdbc;

    public PortfolioAccessInterceptor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        Matcher p = PORTFOLIO.matcher(path);
        Matcher r = RUN.matcher(path);
        Long portfolioId = null;
        String what = "Portfolio";
        if (p.matches()) {
            portfolioId = Long.parseLong(p.group(1));
        } else if (r.matches()) {
            what = "Optimisation run";
            List<Long> ids = jdbc.queryForList("SELECT portfolio_id FROM optimization_run WHERE id = ?", Long.class,
                    Long.parseLong(r.group(1)));
            if (ids.isEmpty()) {
                throw new NotFoundException(what + " " + r.group(1) + " not found");
            }
            portfolioId = ids.getFirst();
        }
        if (portfolioId == null) {
            return true;
        }
        CurrentUser user = CurrentUser.get();
        if (!user.admin() && !isMember(portfolioId, user.id())) {
            throw new NotFoundException(what + " " + (p.matches() ? p.group(1) : r.group(1)) + " not found");
        }
        Permission needed = required(request.getMethod(), path);
        if (!user.can(needed)) {
            throw new ForbiddenException("Your role " + user.roles() + " does not allow " + needed + " here");
        }
        return true;
    }

    static Permission required(String method, String path) {
        if ("GET".equals(method) || "HEAD".equals(method) || READ_ONLY_POSTS.stream().anyMatch(path::endsWith)) {
            return Permission.VIEW;
        }
        if (path.endsWith("/approve") || path.endsWith("/reject")) {
            return Permission.APPROVE;
        }
        return Permission.TRADE;
    }

    private boolean isMember(long portfolioId, long userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM portfolio_member WHERE portfolio_id = ? AND user_id = ?",
                Integer.class, portfolioId, userId);
        return n != null && n > 0;
    }
}
