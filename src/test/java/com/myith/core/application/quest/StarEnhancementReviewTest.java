package com.myith.core.application.quest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.myith.core.adapter.in.web.AiEnhancementController;
import com.myith.core.adapter.in.web.QuestController;
import com.myith.core.adapter.out.cache.InMemoryAiEnhancementResultStore;
import com.myith.core.adapter.out.persistence.*;
import com.myith.core.application.dashboard.SnapshotService;
import com.myith.core.application.port.*;
import com.myith.core.application.quest.QuestDetailService.EnhancementRequest;
import com.myith.core.application.quest.QuestDetailService.StarDto;
import com.myith.core.common.GlobalExceptionHandler;
import com.myith.core.domain.roadmap.GenerationState;
import com.myith.core.domain.roadmap.Quest;
import com.myith.core.domain.roadmap.Roadmap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = {"spring.jpa.hibernate.ddl-auto=none",
        "policy.optimistic-lock.max-retries=3", "policy.certification.max-display-count=3"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ContextConfiguration(classes = StarEnhancementReviewTest.Config.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class StarEnhancementReviewTest {
    @Configuration
    @AutoConfigurationPackage(basePackages = "com.myith.core.adapter.out.persistence")
    @Import({QuestDetailService.class, QuestWriteFacade.class, StarEnhancementReview.class,
            QuestRepositoryAdapter.class, RoadmapRepositoryAdapter.class, StarRecordRepositoryAdapter.class,
            OutboxRepositoryAdapter.class, InMemoryAiEnhancementResultStore.class, ObjectMapper.class})
    static class Config {}

    private static final String SCHEMA = "star_" + UUID.randomUUID().toString().replace("-", "");
    private static final String PG = System.getenv("MYITH_TEST_PG_PORT");
    private static final StarDto DRAFT = new StarDto("지원 요청", "목록 조회", "인덱스 검토", "지연 감소");
    private static final StarDto PROPOSAL = new StarDto("지원 요청", "목록 조회", "인덱스를 검토했습니다.", "지연 감소");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry config) {
        config.add("jwt.secret", () -> UUID.randomUUID().toString());
        if (PG == null) {
            config.add("spring.datasource.url", () -> "jdbc:h2:mem:" + SCHEMA
                    + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000");
            config.add("spring.datasource.driver-class-name", () -> "org.h2.Driver");
            config.add("spring.datasource.username", () -> "sa");
            config.add("spring.datasource.password", () -> "");
        } else {
            config.add("spring.datasource.url", () -> "jdbc:postgresql://127.0.0.1:" + Integer.parseInt(PG)
                    + "/myith_core_test?currentSchema=" + SCHEMA);
            config.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
            config.add("spring.datasource.username", () -> "myith_test");
            config.add("spring.datasource.password", () -> System.getenv("MYITH_TEST_PG_PASSWORD"));
            config.add("spring.jpa.properties.hibernate.default_schema", () -> SCHEMA);
        }
    }

    @Autowired JdbcTemplate db;
    @Autowired QuestDetailService service;
    @Autowired QuestWriteFacade writes;
    @Autowired QuestRepository quests;
    @Autowired RoadmapRepository roadmaps;
    @Autowired OutboxRepository outbox;
    @Autowired AiEnhancementResultStore cache;
    @Autowired ObjectMapper mapper;
    @MockitoBean SnapshotService snapshots;
    @MockitoBean NcsReadRepository ncs;
    @MockitoBean JobProfileReadRepository profiles;
    @MockitoBean UserQuestGuidanceReadRepository guidance;
    @MockitoBean DashboardSnapshotRepository dashboard;
    private MockMvc mvc;
    private Long quest;
    private Long roadmap;

    @BeforeAll
    void createTables() {
        if (PG != null) db.execute("CREATE SCHEMA " + SCHEMA);
        db.execute("""
                CREATE TABLE roadmap(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, user_id BIGINT,
                  job_code VARCHAR, profile_version INT, status VARCHAR, generation_state VARCHAR, retry_count INT,
                  created_at TIMESTAMP WITH TIME ZONE, updated_at TIMESTAMP WITH TIME ZONE,
                  archived_at TIMESTAMP WITH TIME ZONE, deleted_at TIMESTAMP WITH TIME ZONE)
                """);
        db.execute("""
                CREATE TABLE quest(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, roadmap_id BIGINT,
                  skill_code VARCHAR, axis_code VARCHAR, level INT, order_in_level INT, title VARCHAR,
                  completion_criteria VARCHAR, ncs_unit_code VARCHAR, guidance VARCHAR, source VARCHAR, status VARCHAR,
                  completed_at TIMESTAMP, version BIGINT, created_at TIMESTAMP, updated_at TIMESTAMP, deleted_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE star_record(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, quest_id BIGINT UNIQUE,
                  user_id BIGINT, situation TEXT, task TEXT, action TEXT, result TEXT, completeness VARCHAR,
                  tags VARCHAR ARRAY, created_at TIMESTAMP WITH TIME ZONE, updated_at TIMESTAMP WITH TIME ZONE, deleted_at TIMESTAMP)
                """);
        db.execute("""
                CREATE TABLE outbox(id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY, aggregate_type VARCHAR,
                  aggregate_id VARCHAR, event_id UUID UNIQUE, event_type VARCHAR, payload JSONB, status VARCHAR,
                  retry_count INT, created_at TIMESTAMP WITH TIME ZONE, published_at TIMESTAMP)
                """);
        mvc = MockMvcBuilders.standaloneSetup(new QuestController(service, writes),
                        new AiEnhancementController(cache, outbox, mapper, 60))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterAll
    void dropSchema() {
        if (PG != null) db.execute("DROP SCHEMA " + SCHEMA + " CASCADE");
    }

    @BeforeEach
    void setup() {
        db.update("DELETE FROM outbox");
        roadmap = roadmaps.save(Roadmap.create(7L, "server", 1, GenerationState.READY)).getId();
        quest = quests.save(Quest.createCustomQuest(roadmap, "tools", 1, 1, "목록 조회")).getId();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(7L, null, List.of()));
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    private String version() {
        return service.getDetail(7L, quest).starVersion();
    }

    private EnhancementRequest request() {
        return service.requestAiEnhancement(7L, quest, DRAFT, null, null, version());
    }

    private void deliver(UUID id, long owner, StarDto proposal) throws Exception {
        cache.save(id.toString(), mapper.writeValueAsString(Map.of(
                "requestId", id, "userId", owner, "questId", quest, "roadmapId", roadmap,
                "status", "COMPLETED", "enhancedStar", proposal)), 30);
    }

    private void save(String value) {
        writes.saveStar(7L, quest, "지원 요청", "목록 조회", value, "지연 감소");
    }

    private void apply(EnhancementRequest r, StarDto current, StarDto reviewed) {
        service.applyEnhancement(7L, quest, r.id(), r.baseVersion(), current, reviewed);
    }

    private String path() {
        return "/api/quests/qst_" + quest + "/ai-enhancements";
    }

    @Test
    void oldRequestKeepsResponseAndWorkerPayload() throws Exception {
        mvc.perform(post(path()).contentType("application/json").content(mapper.writeValueAsBytes(Map.of("star", DRAFT))))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.requestId").exists())
                .andExpect(jsonPath("$.data.baseVersion").doesNotExist());
        assertEquals(1, outbox.findPending().size());
        assertFalse(outbox.findPending().getFirst().payload().contains("Version"));
        assertNull(service.getDetail(7L, quest).star());
    }

    @Test
    void newClientCanApplyReviewedDraftAndDetectAStaleRequest() throws Exception {
        var detail = mvc.perform(get("/api/quests/qst_" + quest)).andExpect(status().isOk())
                .andReturn().getResponse();
        String version = mapper.readTree(detail.getContentAsByteArray()).at("/data/starVersion").asText();
        String request = mapper.writeValueAsString(Map.of("star", DRAFT, "expectedStarVersion", version));
        var response = mvc.perform(post(path()).contentType("application/json").content(request))
                .andExpect(status().isAccepted()).andReturn().getResponse();
        JsonNode accepted = mapper.readTree(response.getContentAsByteArray()).get("data");
        String id = accepted.get("requestId").asText();
        deliver(UUID.fromString(id.substring(4)), 7L, PROPOSAL);
        var result = mvc.perform(get("/api/ai-enhancements/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED")).andReturn().getResponse();
        var reviewed = mapper.readTree(result.getContentAsByteArray()).at("/data/enhancedStar");
        String body = mapper.writeValueAsString(Map.of("baseVersion", accepted.get("baseVersion").asText(),
                "currentStar", DRAFT, "reviewedStar", reviewed));
        String route = path() + "/" + id + "/apply";
        mvc.perform(post(route).contentType("application/json").content(body)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("OPEN"));
        assertEquals(PROPOSAL, service.getDetail(7L, quest).star());
        assertNotEquals(version, version());
        mvc.perform(post(route).contentType("application/json").content(body))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("STAR_CHANGED"));
        mvc.perform(post(path()).contentType("application/json").content(request)).andExpect(status().isConflict());
        assertEquals(1, outbox.findPending().size());
    }

    @Test
    void sameQuestVersionDoesNotProtectManualEditsButCheckedApplyDoes() throws Exception {
        save("초안");
        var before = service.getDetail(7L, quest);
        var r = request();
        deliver(r.id(), 7L, PROPOSAL);
        save("다른 창의 수정");
        assertEquals(before.version(), service.getDetail(7L, quest).version());
        assertNotEquals(before.starVersion(), version());
        mvc.perform(post(path() + "/aie_" + r.id() + "/apply").contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("baseVersion", r.baseVersion(),
                                "currentStar", DRAFT, "reviewedStar", PROPOSAL))))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error.code").value("STAR_CHANGED"));
        assertEquals("다른 창의 수정", service.getDetail(7L, quest).star().action());
        // 기존 화면이 검토한 보완안을 일반 저장으로 보내는 경우를 같은 입력으로 비교한다.
        mvc.perform(put("/api/quests/qst_" + quest + "/star").contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("star", PROPOSAL,
                                "source", "ai-assisted", "aiEnhancementId", "aie_" + r.id()))))
                .andExpect(status().isOk());
        assertEquals(PROPOSAL, service.getDetail(7L, quest).star());
    }

    @Test
    void editedDraftOrDifferentProposalCannotBeApplied() throws Exception {
        var r = request();
        deliver(r.id(), 7L, PROPOSAL);
        assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, PROPOSAL, PROPOSAL));
        assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, DRAFT, DRAFT));
        var other = request();
        deliver(other.id(), 7L, PROPOSAL);
        assertThrows(StarEnhancementReview.Conflict.class, () ->
                service.applyEnhancement(7L, quest, other.id(), r.baseVersion(), DRAFT, PROPOSAL));
        assertNull(service.getDetail(7L, quest).star());
    }

    @Test
    void resultMustBelongToRequesterAndQuestAndStillBeAvailable() throws Exception {
        var r = request();
        assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, DRAFT, PROPOSAL));
        deliver(r.id(), 8L, PROPOSAL);
        assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, DRAFT, PROPOSAL));
        assertThrows(QuestManageService.QuestNotFoundException.class, () ->
                service.applyEnhancement(8L, quest, r.id(), r.baseVersion(), DRAFT, PROPOSAL));
        assertThrows(QuestManageService.QuestNotFoundException.class, () ->
                service.applyEnhancement(7L, quest + 1, r.id(), r.baseVersion(), DRAFT, PROPOSAL));
        assertNull(service.getDetail(7L, quest).star());
    }

    @Test
    void expiredFailedOrMismatchedWorkerResultCannotReplaceSavedStar() throws Exception {
        save("기존 경험");
        var r = request();
        String id = r.id().toString();
        deliver(r.id(), 7L, PROPOSAL);
        ObjectNode valid = (ObjectNode) mapper.readTree(cache.find(id).orElseThrow());
        for (var invalid : List.of(valid.deepCopy().put("status", "FAILED"),
                valid.deepCopy().put("requestId", UUID.randomUUID().toString()),
                valid.deepCopy().put("roadmapId", roadmap + 1),
                valid.deepCopy().put("questId", quest + 1),
                valid.deepCopy().putNull("userId"), valid.deepCopy().putNull("enhancedStar"))) {
            cache.save(id, invalid.toString(), 30);
            var error = assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, DRAFT, PROPOSAL));
            assertEquals("PROPOSAL_UNAVAILABLE", error.code);
        }
        cache.save(id, valid.toString(), 0);
        assertThrows(StarEnhancementReview.Conflict.class, () -> apply(r, DRAFT, PROPOSAL));
        assertEquals("기존 경험", service.getDetail(7L, quest).star().action());
    }

    @Test
    void malformedReviewAndTooLongInputFailBeforeWrite() throws Exception {
        var r = request();
        String route = path() + "/aie_" + r.id() + "/apply";
        mvc.perform(post(route).contentType("application/json").content("{}"))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post(route).contentType("application/json")
                        .content(mapper.writeValueAsBytes(Map.of("baseVersion", r.baseVersion(),
                                "currentStar", DRAFT, "reviewedStar", Map.of("action", "A".repeat(2001))))))
                .andExpect(status().isUnprocessableEntity());
        assertNull(service.getDetail(7L, quest).star());
    }

    @Test
    void concurrentFirstApplyAcceptsOneOfFourDistinctProposals() throws Exception {
        var start = new CyclicBarrier(4);
        try (var pool = Executors.newFixedThreadPool(4)) {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<String>>();
            for (int i = 0; i < 4; i++) {
                var r = request();
                var suggestion = new StarDto("지원 요청", "목록 조회", "서로 다른 제안 " + i, "지연 감소");
                deliver(r.id(), 7L, suggestion);
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    try {
                        apply(r, DRAFT, suggestion);
                        return suggestion.action();
                    } catch (StarEnhancementReview.Conflict e) {
                        assertEquals("STAR_CHANGED", e.code);
                        return null;
                    }
                }));
            }
            int accepted = 0;
            for (var future : futures) {
                String action = future.get(15, TimeUnit.SECONDS);
                if (action == null) continue;
                accepted++;
                assertEquals(action, service.getDetail(7L, quest).star().action());
            }
            assertEquals(1, accepted);
            assertEquals(1, db.queryForObject("SELECT count(*) FROM star_record WHERE quest_id = ?", Integer.class, quest));
        }
    }
}
