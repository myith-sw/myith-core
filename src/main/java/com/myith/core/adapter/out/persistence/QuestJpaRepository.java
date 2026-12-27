package com.myith.core.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface QuestJpaRepository extends JpaRepository<QuestJpaEntity, Long> {

    List<QuestJpaEntity> findByRoadmapIdAndDeletedAtIsNull(Long roadmapId);

    Optional<QuestJpaEntity> findByIdAndDeletedAtIsNull(Long id);

    // 아직 STAR 행이 없는 첫 저장도 직렬화할 수 있도록 부모 퀘스트를 잠근다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select q from QuestJpaEntity q where q.id = :id and q.deletedAt is null")
    Optional<QuestJpaEntity> findByIdForStarUpdate(@Param("id") Long id);

    @Modifying
    @Query("UPDATE QuestJpaEntity q SET q.deletedAt = CAST(CURRENT_TIMESTAMP AS Instant) WHERE q.roadmapId IN :roadmapIds AND q.deletedAt IS NULL")
    void softDeleteByRoadmapIds(@Param("roadmapIds") List<Long> roadmapIds);

    long countByRoadmapIdAndStatusAndDeletedAtIsNull(Long roadmapId, String status);
}
