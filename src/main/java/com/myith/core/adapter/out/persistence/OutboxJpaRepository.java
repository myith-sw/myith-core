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

    @Query("SELECT o.createdAt FROM OutboxJpaEntity o WHERE o.eventId = :eventId")
    Optional<Instant> findCreatedAtByEventId(@Param("eventId") UUID eventId);
}
