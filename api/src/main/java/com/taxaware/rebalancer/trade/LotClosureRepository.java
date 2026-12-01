package com.taxaware.rebalancer.trade;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LotClosureRepository extends JpaRepository<LotClosure, Long> {
    List<LotClosure> findByTradeId(Long tradeId);

    /** Loss sales of these securities in the window whose loss is not yet fully matched to a replacement. */
    @org.springframework.data.jpa.repository.Query("""
            select c from LotClosure c join fetch c.trade t join fetch c.lot l
            where t.portfolioId in :portfolioIds and t.instrument.id in :securityIds
              and t.tradeDate between :from and :to and c.realizedGain < 0 and c.washMatchedQty < c.quantity
            order by t.tradeDate, c.id
            """)
    List<LotClosure> findUnmatchedLosses(java.util.Collection<Long> portfolioIds,
                                         java.util.Collection<Long> securityIds,
                                         java.time.LocalDate from, java.time.LocalDate to);
}
