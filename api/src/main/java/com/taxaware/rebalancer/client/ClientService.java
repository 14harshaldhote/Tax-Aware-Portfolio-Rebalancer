package com.taxaware.rebalancer.client;

import com.taxaware.rebalancer.common.NotFoundException;
import com.taxaware.rebalancer.portfolio.PortfolioDtos.PortfolioSummary;
import com.taxaware.rebalancer.portfolio.PortfolioService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The client book: the caller's visible portfolios grouped by household, largest client first. */
@Service
@Transactional(readOnly = true)
public class ClientService {

    public record Account(long id, String name, String accountType, BigDecimal totalValue, BigDecimal unrealizedGain,
                          BigDecimal costBasis, int openLots) {
    }

    public record Client(long householdId, String name, String segment, String contactName, String contactEmail,
                         BigDecimal totalValue, BigDecimal unrealizedGain, BigDecimal costBasis, List<Account> accounts) {
    }

    private record Meta(long portfolioId, long householdId, String household, String segment, String accountType,
                        String ownerName, String ownerEmail) {
    }

    private final PortfolioService portfolios;
    private final NamedParameterJdbcTemplate jdbc;

    public ClientService(PortfolioService portfolios, NamedParameterJdbcTemplate jdbc) {
        this.portfolios = portfolios;
        this.jdbc = jdbc;
    }

    public List<Client> clients() {
        List<PortfolioSummary> visible = portfolios.list();
        if (visible.isEmpty()) {
            return List.of();
        }
        Map<Long, Meta> meta = new LinkedHashMap<>();
        jdbc.query("""
                SELECT p.id, p.household_id, h.name, h.segment, p.account_type, u.full_name, u.email
                FROM portfolio p JOIN household h ON h.id = p.household_id JOIN app_user u ON u.id = p.owner_id
                WHERE p.id IN (:ids)
                """, new MapSqlParameterSource("ids", visible.stream().map(PortfolioSummary::id).toList()),
                rs -> {
                    meta.put(rs.getLong(1), new Meta(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getString(7)));
                });

        Map<Long, List<PortfolioSummary>> byHousehold = new LinkedHashMap<>();
        for (PortfolioSummary p : visible) {
            Meta m = meta.get(p.id());
            if (m != null) {
                byHousehold.computeIfAbsent(m.householdId(), k -> new ArrayList<>()).add(p);
            }
        }
        List<Client> clients = new ArrayList<>();
        byHousehold.forEach((hid, list) -> {
            Meta first = meta.get(list.getFirst().id());
            List<Account> accounts = list.stream()
                    .map(p -> new Account(p.id(), p.name(), meta.get(p.id()).accountType(), p.totalValue(),
                            p.unrealizedGain(), p.costBasis(), p.openLots()))
                    .toList();
            clients.add(new Client(hid, first.household(), first.segment(), first.ownerName(), first.ownerEmail(),
                    sum(list, PortfolioSummary::totalValue), sum(list, PortfolioSummary::unrealizedGain),
                    sum(list, PortfolioSummary::costBasis), accounts));
        });
        clients.sort(Comparator.comparing(Client::totalValue).reversed());
        return clients;
    }

    private static BigDecimal sum(List<PortfolioSummary> list, java.util.function.Function<PortfolioSummary, BigDecimal> f) {
        return list.stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** One household the caller can see; 404 when it does not exist or none of its accounts are visible. */
    public Client client(long householdId) {
        return clients().stream().filter(c -> c.householdId() == householdId).findFirst()
                .orElseThrow(() -> new NotFoundException("Household " + householdId + " not found"));
    }
}
