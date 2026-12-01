package com.taxaware.rebalancer.lot;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface TaxLotRepository extends JpaRepository<TaxLot, Long> {

    @Query("""
            select l from TaxLot l join fetch l.instrument
            where l.portfolioId = :portfolioId and l.openQty > 0
            order by l.instrument.ticker, l.acquiredOn
            """)
    List<TaxLot> findOpenLots(Long portfolioId);

    @Query("""
            select l from TaxLot l join fetch l.instrument
            where l.portfolioId = :portfolioId and l.instrument.id = :securityId and l.openQty > 0
            order by l.acquiredOn
            """)
    List<TaxLot> findOpenLots(Long portfolioId, Long securityId);

    /** Open, not-yet-matched lots of these securities bought in the window: possible wash-sale replacements. */
    @Query("""
            select l from TaxLot l join fetch l.instrument
            where l.portfolioId in :portfolioIds and l.instrument.id in :securityIds and l.openQty > 0
              and l.washMatchedQty = 0 and l.acquiredOn between :from and :to
            order by l.acquiredOn, l.id
            """)
    List<TaxLot> findReplacementCandidates(java.util.Collection<Long> portfolioIds,
                                           java.util.Collection<Long> securityIds,
                                           java.time.LocalDate from, java.time.LocalDate to);
}
