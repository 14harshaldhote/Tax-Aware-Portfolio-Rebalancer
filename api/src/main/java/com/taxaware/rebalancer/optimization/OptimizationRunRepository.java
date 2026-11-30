package com.taxaware.rebalancer.optimization;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OptimizationRunRepository extends JpaRepository<OptimizationRun, Long> {

    List<OptimizationRun> findTop20ByPortfolioIdOrderByIdDesc(Long portfolioId);

    /** Locked read so the same proposal cannot be approved twice concurrently. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from OptimizationRun r where r.id = :id")
    Optional<OptimizationRun> findByIdForUpdate(Long id);
}
