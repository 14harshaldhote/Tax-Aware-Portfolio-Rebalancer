package com.taxaware.rebalancer.trade;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TradeRepository extends JpaRepository<Trade, Long> {

    @Query("select t from Trade t join fetch t.instrument where t.portfolioId = :portfolioId "
            + "order by t.tradeDate desc, t.id desc")
    List<Trade> findHistory(Long portfolioId);
}
