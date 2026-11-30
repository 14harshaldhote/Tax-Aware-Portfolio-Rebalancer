package com.taxaware.rebalancer.instrument;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface InstrumentRepository extends JpaRepository<Instrument, Long> {
    List<Instrument> findAllByOrderByTickerAsc();
}
