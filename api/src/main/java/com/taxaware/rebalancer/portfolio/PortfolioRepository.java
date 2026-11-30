package com.taxaware.rebalancer.portfolio;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PortfolioRepository extends JpaRepository<Portfolio, Long> {

    List<Portfolio> findAllByOrderByIdAsc();

    List<Portfolio> findAllByOwnerIdOrderByIdAsc(Long ownerId);

    /** Row lock for trades: two concurrent sells on one portfolio must not both spend the same lots. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Portfolio p where p.id = :id")
    Optional<Portfolio> findByIdForUpdate(Long id);
}
