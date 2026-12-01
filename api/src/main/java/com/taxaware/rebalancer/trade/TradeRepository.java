package com.taxaware.rebalancer.trade;

import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TradeRepository extends JpaRepository<Trade, Long> {

    @Query("select t from Trade t join fetch t.instrument where t.portfolioId = :portfolioId "
            + "order by t.tradeDate desc, t.id desc")
    List<Trade> findHistory(Long portfolioId);

    /** First page of the keyset walk: newest trades first. */
    @Query("select t from Trade t join fetch t.instrument where t.portfolioId = :portfolioId "
            + "order by t.tradeDate desc, t.id desc")
    List<Trade> findPage(Long portfolioId, Pageable page);

    /** Next page: strictly after the cursor (trade date, id) in the same order. Stays fast however deep you go. */
    @Query("select t from Trade t join fetch t.instrument where t.portfolioId = :portfolioId "
            + "and (t.tradeDate < :date or (t.tradeDate = :date and t.id < :id)) "
            + "order by t.tradeDate desc, t.id desc")
    List<Trade> findPageAfter(Long portfolioId, LocalDate date, Long id, Pageable page);
}
