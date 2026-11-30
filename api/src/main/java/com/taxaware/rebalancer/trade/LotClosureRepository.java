package com.taxaware.rebalancer.trade;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LotClosureRepository extends JpaRepository<LotClosure, Long> {
    List<LotClosure> findByTradeId(Long tradeId);
}
