package com.myith.core.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RoadmapJpaRepository extends JpaRepository<RoadmapJpaEntity, Long> {

    Optional<RoadmapJpaEntity> findByIdAndDeletedAtIsNull(Long id);

    List<RoadmapJpaEntity> findByUserIdAndStatusAndDeletedAtIsNull(Long userId, String status);

    @Query("""
            SELECT r.id FROM RoadmapJpaEntity r
            WHERE r.generationState = 'ANALYZING' AND r.updatedAt < :cutoff AND r.deletedAt IS NULL
            ORDER BY r.updatedAt, r.id
            """)
    List<Long> findStuckAnalyzingIds(@Param("cutoff") Instant cutoff);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RoadmapJpaEntity r WHERE r.id = :id AND r.deletedAt IS NULL")
    Optional<RoadmapJpaEntity> findByIdForUpdate(@Param("id") Long id);

    List<RoadmapJpaEntity> findByUserIdAndDeletedAtIsNull(Long userId);

    @Modifying
    @Query("UPDATE RoadmapJpaEntity r SET r.deletedAt = CAST(CURRENT_TIMESTAMP AS Instant) WHERE r.userId = :userId AND r.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") Long userId);
}
