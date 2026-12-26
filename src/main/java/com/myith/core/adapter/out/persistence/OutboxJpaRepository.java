package com.myith.core.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

public interface OutboxJpaRepository extends JpaRepository<OutboxJpaEntity, Long> {
    List<OutboxJpaEntity> findByStatusOrderByCreatedAtAsc(String status);

    @Query("""
            SELECT DISTINCT o.aggregateId FROM OutboxJpaEntity o
            WHERE o.aggregateId IN :ids AND o.eventType = :eventType AND o.createdAt > :since
            """)
    Set<String> recentAggregateIds(
            @Param("ids") List<String> ids,
            @Param("eventType") String eventType,
            @Param("since") Instant since);

    interface OwnedEnhancement {
        Instant getCreatedAt();
        Long getQuestId();
        Long getRoadmapId();
    }

    // 요청 본문에는 STAR 원문이 있으므로 권한 확인에 필요한 세 값만 조회한다.
    @Query("""
            select o.createdAt as createdAt, q.id as questId, r.id as roadmapId
              from OutboxJpaEntity o
              join QuestJpaEntity q on o.aggregateId = cast(q.id as String)
              join RoadmapJpaEntity r on q.roadmapId = r.id
             where o.eventId = :eventId and o.eventType = 'AiEnhancementRequested'
               and o.aggregateType = 'StarRecord' and r.userId = :userId
               and q.deletedAt is null and r.deletedAt is null
            """)
    Optional<OwnedEnhancement> findOwnedEnhancement(@Param("eventId") UUID eventId, @Param("userId") Long userId);
}
