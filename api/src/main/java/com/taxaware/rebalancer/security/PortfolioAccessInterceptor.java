package com.taxaware.rebalancer.security;

import com.taxaware.rebalancer.common.NotFoundException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * Ownership check in one place: a user may only touch their own portfolios and the runs on them.
 *
 * <p>Every portfolio endpoint lives under /api/v1/portfolios/{id} and every run endpoint under
 * /api/v1/optimizations/{runId}, so checking the URL here covers all controllers, including ones
 * added later, without each having to remember. Someone else's portfolio answers 404, not 403, so
 * ids can't be probed for existence. Admins may see everything.
 */
@Component
public class PortfolioAccessInterceptor implements HandlerInterceptor {

    private static final Pattern PORTFOLIO = Pattern.compile("^/api/v1/portfolios/(\\d+)(/.*)?$");
    private static final Pattern RUN = Pattern.compile("^/api/v1/optimizations/(\\d+)(/.*)?$");

    private final JdbcTemplate jdbc;

    public PortfolioAccessInterceptor(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        Matcher p = PORTFOLIO.matcher(path);
        Matcher r = RUN.matcher(path);
        if (p.matches()) {
            check("SELECT owner_id FROM portfolio WHERE id = ?", Long.parseLong(p.group(1)), "Portfolio");
        } else if (r.matches()) {
            check("SELECT p.owner_id FROM optimization_run o JOIN portfolio p ON p.id = o.portfolio_id WHERE o.id = ?",
                    Long.parseLong(r.group(1)), "Optimisation run");
        }
        return true;
    }

    private void check(String sql, long id, String what) {
        CurrentUser user = CurrentUser.get();
        if (user.admin()) {
            return;
        }
        List<Long> owner = jdbc.queryForList(sql, Long.class, id);
        if (owner.isEmpty() || owner.getFirst() != user.id()) {
            throw new NotFoundException(what + " " + id + " not found");
        }
    }
}
