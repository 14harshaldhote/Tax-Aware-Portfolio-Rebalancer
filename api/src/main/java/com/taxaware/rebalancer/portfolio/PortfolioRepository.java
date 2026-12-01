package com.taxaware.rebalancer.portfolio;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface PortfolioRepository extends JpaRepository<Portfolio, Long> {

    List<Portfolio> findAllByOrderByIdAsc();

    List<Portfolio> findAllByOwnerIdOrderByIdAsc(Long ownerId);

    /** Portfolios the user is a member of (owner, or staff assigned to it). */
    @Query(value = """
            SELECT p.* FROM portfolio p JOIN portfolio_member m ON m.portfolio_id = p.id
            WHERE m.user_id = :userId ORDER BY p.id
            """, nativeQuery = true)
    List<Portfolio> findAllForMember(Long userId);

    Page<Portfolio> findAllBy(Pageable page);

    @Query(value = """
            SELECT p.* FROM portfolio p JOIN portfolio_member m ON m.portfolio_id = p.id
            WHERE m.user_id = :userId
            """, countQuery = """
            SELECT COUNT(*) FROM portfolio_member m WHERE m.user_id = :userId
            """, nativeQuery = true)
    Page<Portfolio> findPageForMember(Long userId, Pageable page);

    /** Row lock for trades: two concurrent sells on one portfolio must not both spend the same lots. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Portfolio p where p.id = :id")
    Optional<Portfolio> findByIdForUpdate(Long id);
}
