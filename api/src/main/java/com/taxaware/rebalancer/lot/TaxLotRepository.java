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
}
