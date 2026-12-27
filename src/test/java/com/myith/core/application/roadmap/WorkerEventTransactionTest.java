package com.myith.core.application.roadmap;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.adapter.in.messaging.WorkerEventConsumer;
import com.myith.core.adapter.in.sse.SseRegistry;
import com.myith.core.adapter.out.persistence.JobProfileJpaRepository;
import com.myith.core.adapter.out.persistence.NcsUnitJpaRepository;
import com.myith.core.adapter.out.persistence.OutboxJpaRepository;
import com.myith.core.adapter.out.persistence.ProcessedEventJpaRepository;
import com.myith.core.adapter.out.persistence.StarRecordJpaRepository;
import com.myith.core.adapter.out.persistence.RoadmapRepositoryAdapter;
import com.myith.core.application.port.AiEnhancementResultStore;
import com.myith.core.application.port.CharacterRepository;
import com.myith.core.application.port.DashboardSnapshotRepository;
import com.myith.core.application.port.DiagnosisRepository;
import com.myith.core.application.port.OutboxRepository;
import com.myith.core.application.port.QuestRepository;
import com.myith.core.domain.dashboard.AxisAggregator;
import com.myith.core.domain.dashboard.GrowthStagePolicy;
import com.myith.core.domain.roadmap.Quest;
import com.myith.core.application.port.JobProfileReadRepository;
import com.myith.core.application.port.RoadmapRepository;
import com.myith.core.application.port.UserCompetencyReadRepository;
import com.myith.core.domain.roadmap.GenerationState;
import com.myith.core.domain.roadmap.MasteryMerger.CompetencyEntry;
import com.myith.core.domain.roadmap.Roadmap;
import com.myith.core.domain.roadmap.RoadmapStatus;
import com.myith.core.scheduler.ConsistencyScheduler;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(showSql = false, properties = {
        "spring.jpa.hibernate.ddl-auto=none", "policy.consistency.max-retries=3",
        "policy.ai-enhancement.result-ttl-minutes=30", "policy.analysis.timeout-seconds=180"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = WorkerEventTransactionTest.TestConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class WorkerEventTransactionTest {
    @Configuration
    @AutoConfigurationPackage(basePackages = "com.myith.core.adapter.out.persistence")
    @Import({WorkerEventConsumer.class, WorkerEventService.class, ConsistencyScheduler.class,
            RoadmapRepositoryAdapter.class, RoadmapCreateService.class, ObjectMapper.class})
    static class TestConfig {}

    private static final String SCHEMA = "test_" + UUID.randomUUID().toString().replace("-", "");
    private static final String PG_PORT = System.getenv("MYITH_TEST_PG_PORT");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry config) {
        // 임의의 애플리케이션 DB 연결 문자열을 받지 않는다. 테스트별 스키마만 쓴다.
        if (PG_PORT == null) {
            config.add("spring.datasource.url", () -> "jdbc:h2:mem:" + SCHEMA
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
            config.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
            config.add("spring.datasource.username", () -> "sa");
            config.add("spring.datasource.password", () -> "");
        } else {
            config.add("spring.datasource.url", () -> "jdbc:postgresql://127.0.0.1:" + Integer.parseInt(PG_PORT)
                    + "/myith_core_test?currentSchema=" + SCHEMA);
            config.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            config.add("spring.datasource.username", () -> "myith_test");
            config.add("spring.datasource.password", () -> System.getenv("MYITH_TEST_PG_PASSWORD"));
            config.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired WorkerEventService service;
    @Autowired RoadmapCreateService creation;
    @Autowired WorkerEventConsumer consumer;
    @Autowired ConsistencyScheduler scheduler;
    @Autowired RoadmapRepository roadmaps;
    @Autowired ProcessedEventJpaRepository events;
    @Autowired TransactionTemplate tx;
    @Autowired JobProfileJpaRepository jobQueries;
    @Autowired OutboxJpaRepository outboxQueries;
    @Autowired NcsUnitJpaRepository unitQueries;
    @Autowired StarRecordJpaRepository starQueries;

    @MockitoBean SseRegistry sse;
    @MockitoBean JobProfileReadRepository profiles;
    @MockitoBean DiagnosisRepository diagnoses;
    @MockitoBean UserCompetencyReadRepository competencies;
    @MockitoBean CharacterRepository characters;
    @MockitoBean OutboxRepository outbox;
    @MockitoBean GrowthStagePolicy stages;
    @MockitoBean AxisAggregator axes;
    @MockitoBean QuestRepository quests;
    @MockitoBean DashboardSnapshotRepository snapshots;
    @MockitoBean AiEnhancementResultStore results;

    @BeforeAll
    void createSchema() {
        if (PG_PORT != null) db.execute("CREATE SCHEMA " + SCHEMA);
        db.execute("CREATE TABLE quest(id BIGINT PRIMARY KEY, roadmap_id BIGINT, deleted_at TIMESTAMP)");
        db.execute("CREATE TABLE outbox(aggregate_id VARCHAR(20), aggregate_type VARCHAR(30), event_id UUID, event_type VARCHAR(30), created_at TIMESTAMP WITH TIME ZONE)");
        db.execute("CREATE TABLE processed_event(event_id UUID PRIMARY KEY, consumed_at TIMESTAMP NOT NULL)");
        db.execute("""
                CREATE TABLE roadmap (
                    id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, user_id BIGINT NOT NULL,
                    job_code VARCHAR(50) NOT NULL, profile_version INT NOT NULL, status VARCHAR(32) NOT NULL,
                    generation_state VARCHAR(32) NOT NULL, retry_count INT NOT NULL,
                    created_at TIMESTAMP WITH TIME ZONE NOT NULL, updated_at TIMESTAMP WITH TIME ZONE NOT NULL,
                    archived_at TIMESTAMP WITH TIME ZONE, deleted_at TIMESTAMP WITH TIME ZONE
                )
                """);
        // 조립 함수의 첫 쓰기를 대신한다. 그 뒤 예외가 나면 이 행도 사라져야 한다.
        db.execute("CREATE TABLE assembly_write(roadmap_id BIGINT NOT NULL, status VARCHAR(32) NOT NULL)");
    }

    @AfterAll
    void dropSchema() {
        if (PG_PORT != null) db.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
    }

    @BeforeEach
    void prepare() {
        db.update("DELETE FROM roadmap");
        db.update("DELETE FROM assembly_write");
        db.update("DELETE FROM processed_event");
        when(profiles.findByJobCodeAndVersion("server", 1)).thenReturn(Optional.of(
                new JobProfileReadRepository.JobProfileData("server", 1, "[]",
                        "[{\"skillCode\":\"git\",\"axisCode\":\"tools\",\"skillName\":\"Git\"}]",
                        "[{\"level\":1,\"skillCodes\":[\"git\"]}]", "[]", "[]", "[]", "[]")));
        when(sse.hasConnection(anyLong())).thenReturn(true);
        when(stages.initialStage()).thenReturn("시작");
        when(stages.determine(any())).thenReturn("시작");
        when(axes.aggregate(anyList())).thenReturn(BigDecimal.ZERO);
        when(quests.saveAll(anyList())).thenAnswer(call -> {
            List<Quest> items = call.getArgument(0);
            for (Quest quest : items) {
                db.update("INSERT INTO assembly_write VALUES (?, ?)", quest.getRoadmapId(), quest.getStatus().name());
            }
            return items;
        });
    }

    private long pending(int retryCount) {
        Instant old = Instant.now().minusSeconds(600);
        return roadmaps.save(Roadmap.restore(null, 1L, "server", 1, RoadmapStatus.ACTIVE,
                GenerationState.ANALYZING, retryCount, old, old, null, null)).getId();
    }

    private int writes() {
        return db.queryForObject("SELECT count(*) FROM assembly_write", Integer.class);
    }

    private void receive(UUID eventId, long id) {
        String payload = "{\"roadmapId\":" + id + ",\"competencies\":[]}";
        consumer.handleWorkerEvent(MessageBuilder.withBody(payload.getBytes(StandardCharsets.UTF_8))
                .setHeader("eventType", "CompetencyExtracted")
                .setHeader("eventId", eventId.toString()).build());
    }

    @Test
    void duplicateDeliveryClaimsOnceAndNotifiesOnlyAfterCommit() {
        long id = pending(0);
        UUID eventId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            receive(eventId, id);
            verifyNoInteractions(sse);
        });
        receive(eventId, id);
        assertEquals(1, events.count());
        assertEquals(1, writes());
        assertEquals(GenerationState.READY, roadmaps.findById(id).orElseThrow().getGenerationState());
        verify(sse, never()).send(eq(id), eq("progress"), any());
        verify(sse).send(id, "done", Map.of("roadmapId", "rmp_" + id));
        verify(sse).complete(id);
    }

    @Test
    void rollbackCancelsNotificationAndAllowsSameEventAgain() {
        long id = pending(0);
        UUID eventId = UUID.randomUUID();
        tx.executeWithoutResult(status -> {
            service.competencyExtracted(eventId, id);
            assertEquals(1, writes());
            status.setRollbackOnly();
        });
        assertFalse(events.existsById(eventId));
        assertEquals(0, writes());
        verifyNoInteractions(sse);
        receive(eventId, id);
        assertEquals(1, writes());
        verify(sse).complete(id);
    }

    @Test
    void failedAssemblyDoesNotCommitPartialWritesOrBlockNextRecovery() {
        long bad = pending(2);
        long good = pending(2);
        UUID eventId = UUID.randomUUID();
        doThrow(new IllegalStateException("스냅샷 저장 실패")).when(snapshots)
                .save(eq(bad), any(), any(), any(), any(), anyLong());
        receive(eventId, bad);
        assertFalse(events.existsById(eventId));
        assertEquals(0, writes());
        scheduler.scan();
        assertEquals(1, writes());
        assertEquals(GenerationState.ANALYZING, roadmaps.findById(bad).orElseThrow().getGenerationState());
        assertEquals(2, roadmaps.findById(bad).orElseThrow().getRetryCount());
        assertEquals(GenerationState.READY, roadmaps.findById(good).orElseThrow().getGenerationState());
        verify(sse, never()).complete(bad);
        verify(sse).send(good, "done", Map.of("roadmapId", "rmp_" + good));
    }

    @Test
    void rescanUsesLatestCutoffRetryAndCompetencyOnlyOnce() {
        long id = pending(0);
        Instant cutoff = Instant.now().minusSeconds(180);
        service.recover(id, cutoff);
        service.recover(id, cutoff);
        assertEquals(1, roadmaps.findById(id).orElseThrow().getRetryCount());
        assertEquals(0, writes());
        verify(competencies).findByRoadmapId(id);
        long ready = pending(0);
        when(competencies.findByRoadmapId(ready)).thenReturn(
                Map.of("git", new CompetencyEntry(BigDecimal.ONE, "테스트")));
        scheduler.scan();
        verify(competencies).findByRoadmapId(ready);
        assertEquals("ALREADY_KNOWN", db.queryForObject("SELECT status FROM assembly_write", String.class));
        assertEquals(1, writes());
        receive(UUID.randomUUID(), ready);
        assertEquals(1, writes());
    }

    @Test
    void softDeleteExcludesRoadmapFromBothQueries() {
        long id = pending(0);
        tx.executeWithoutResult(status -> roadmaps.softDeleteByUserId(1L));
        assertTrue(roadmaps.findStuckAnalyzingIds(Instant.now()).isEmpty());
        receive(UUID.randomUUID(), id);
        assertTrue(roadmaps.findById(id).isEmpty());
        assertEquals(0, writes());
    }

    @Test
    void missingProfileFailsAndDeletedRoadmapIsExcluded() {
        long id = pending(0);
        long deleted = pending(0);
        db.update("UPDATE roadmap SET deleted_at = CURRENT_TIMESTAMP WHERE id = ?", deleted);
        when(profiles.findByJobCodeAndVersion("server", 1)).thenReturn(Optional.empty());
        receive(UUID.randomUUID(), id);
        receive(UUID.randomUUID(), deleted);
        assertEquals(GenerationState.FAILED, roadmaps.findById(id).orElseThrow().getGenerationState());
        verify(sse).send(eq(id), eq("error"), any());
        verify(sse, never()).complete(deleted);
        assertEquals(0, writes());
    }

    @Test
    void concurrentFanoutAndRecoveryProduceOneAssembly() throws Exception {
        long id = pending(2);
        UUID eventId = UUID.randomUUID();
        Instant cutoff = Instant.now().minusSeconds(180);
        CountDownLatch start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = List.<Runnable>of(
                    () -> service.competencyExtracted(eventId, id),
                    () -> service.competencyExtracted(eventId, id),
                    () -> service.competencyExtracted(UUID.randomUUID(), id),
                    () -> service.recover(id, cutoff));
            var futures = tasks.stream().map(task -> pool.submit(() -> {
                start.await();
                task.run();
                return null;
            })).toList();
            start.countDown();
            for (var future : futures) future.get(10, TimeUnit.SECONDS);
        }
        assertEquals(2, events.count());
        assertEquals(1, writes());
        verify(sse).complete(id);
    }

    @Test
    void invalidUploadStopsBeforeRoadmapCreationAndEventPublication() {
        String key = "uploads/2/" + UUID.randomUUID() + "/경험.pdf";
        var cmd = new RoadmapCreateService.CreateCommand("server", 1, "test", "name", List.of(), null,
                List.of(new RoadmapCreateService.ExperienceDto(null, null, key)));
        assertThrows(com.myith.core.application.upload.UploadService.InvalidFileException.class,
                () -> creation.create(1L, cmd));
        assertEquals(0, db.queryForObject("SELECT count(*) FROM roadmap", Integer.class));
        org.mockito.Mockito.verifyNoInteractions(outbox);
    }

    @Test
    void resultOwnershipFollowsOnlyLiveQuestsAndRoadmaps() {
        long roadmap = pending(0);
        UUID eventId = UUID.randomUUID();
        db.update("INSERT INTO quest(id,roadmap_id) VALUES (31,?)", roadmap);
        db.update("INSERT INTO outbox VALUES ('31','StarRecord',?,'AiEnhancementRequested',CURRENT_TIMESTAMP)", eventId);
        var row = outboxQueries.findOwnedEnhancement(eventId, 1L).orElseThrow();
        assertEquals(31L, row.getQuestId());
        assertEquals(roadmap, row.getRoadmapId());
        assertTrue(outboxQueries.findOwnedEnhancement(eventId, 2L).isEmpty());
        db.update("UPDATE quest SET deleted_at=CURRENT_TIMESTAMP WHERE id=31");
        assertTrue(outboxQueries.findOwnedEnhancement(eventId, 1L).isEmpty());
        db.update("UPDATE quest SET deleted_at=NULL WHERE id=31");
        db.update("UPDATE roadmap SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", roadmap);
        assertTrue(outboxQueries.findOwnedEnhancement(eventId, 1L).isEmpty());
    }

    @Test
    void batchReadsRespectLatestProfileAndExcludeDeletedOrForeignRecords() {
        // 격리한 스키마에 조회 투영에 필요한 테스트 열만 둔다.
        db.execute("CREATE TABLE job_profile(job_code VARCHAR(20), version INT, axes JSONB)");
        String axes = "[{\"axisName\":\"API\"}]";
        String json = PG_PORT == null ? "? FORMAT JSON" : "CAST(? AS JSONB)";
        db.update("INSERT INTO job_profile VALUES ('server', 1, " + json + ")", "[]");
        db.update("INSERT INTO job_profile VALUES ('server', 2, " + json + ")", axes);
        var latest = jobQueries.findLatestAxes(List.of("server", "missing"));
        assertEquals(1, latest.size());
        assertEquals("server", latest.getFirst().getJobCode());
        assertTrue(latest.getFirst().getAxes().contains("API"));

        db.execute("INSERT INTO outbox(aggregate_id,event_type,created_at) VALUES ('app','JobProfileBuildRequested',CURRENT_TIMESTAMP)");
        assertEquals(java.util.Set.of("app"), outboxQueries.recentAggregateIds(
                List.of("web", "app"), "JobProfileBuildRequested", Instant.now().minusSeconds(3600)));

        db.execute("CREATE TABLE ncs_unit(code VARCHAR(20), name VARCHAR(20))");
        db.execute("INSERT INTO ncs_unit VALUES ('A', '단위 A')");
        assertEquals("단위 A", unitQueries.findByCodeIn(List.of("A", "B")).getFirst().getName());

        db.execute("""
                CREATE TABLE star_record(id BIGINT, user_id BIGINT, quest_id BIGINT,
                    situation TEXT, task TEXT, action TEXT, result TEXT, completeness TEXT,
                    created_at TIMESTAMP, updated_at TIMESTAMP, deleted_at TIMESTAMP, tags
                """ + (PG_PORT == null ? "VARCHAR ARRAY)" : "VARCHAR[])"));
        db.execute("""
                INSERT INTO star_record(id, user_id, quest_id, deleted_at)
                VALUES (1, 1, 10, NULL), (2, 2, 11, NULL), (3, 1, 12, CURRENT_TIMESTAMP)
                """);
        var rows = starQueries.findByUserIdAndQuestIdInAndDeletedAtIsNull(1L, List.of(10L, 11L, 12L));
        assertEquals(1, rows.size());
        assertEquals(10L, rows.getFirst().toDomain().getQuestId());
    }

    @Test
    void enhancementIsStoredOnceAndNotificationKeepsPrefix() {
        long id = pending(0);
        UUID eventId = UUID.randomUUID();
        String request = UUID.randomUUID().toString();
        String payload = "{\"roadmapId\":" + id + ",\"requestId\":\"" + request + "\"}";
        var message = MessageBuilder.withBody(payload.getBytes(StandardCharsets.UTF_8))
                .setHeader("eventType", "AiEnhancementCompleted")
                .setHeader("eventId", eventId.toString()).build();
        tx.executeWithoutResult(status -> {
            consumer.handleWorkerEvent(message);
            status.setRollbackOnly();
        });
        verifyNoInteractions(results, sse);
        consumer.handleWorkerEvent(message);
        consumer.handleWorkerEvent(message);
        verify(results).save(request, payload, 30);
        verify(sse).send(id, "aiEnhancementCompleted", Map.of("requestId", "aie_" + request));
    }
}
