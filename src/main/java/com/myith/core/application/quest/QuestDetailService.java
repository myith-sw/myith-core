package com.myith.core.application.quest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.application.dashboard.SnapshotService;
import com.myith.core.application.port.*;
import com.myith.core.application.port.JobProfileReadRepository.JobProfileData;
import com.myith.core.application.port.NcsReadRepository.CertificationData;
import com.myith.core.application.port.NcsReadRepository.NcsUnitData;
import com.myith.core.domain.roadmap.*;
import com.myith.core.domain.roadmap.RoadmapAssembler.Prerequisite;
import com.myith.core.domain.star.StarRecord;
import com.myith.core.application.roadmap.RoadmapQueryService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
public class QuestDetailService {

    private final QuestRepository questRepository;
    private final RoadmapRepository roadmapRepository;
    private final StarRecordRepository starRecordRepository;
    private final OutboxRepository outboxRepository;
    private final StarEnhancementReview review;
    private final SnapshotService snapshotService;
    private final NcsReadRepository ncsReadRepository;
    private final JobProfileReadRepository jobProfileReadRepository;
    private final UserQuestGuidanceReadRepository guidanceReadRepository;
    private final DashboardSnapshotRepository snapshotRepository;
    private final ObjectMapper objectMapper;
    private final int maxRetries;
    private final int certMaxDisplayCount;

    public QuestDetailService(QuestRepository questRepository,
                              RoadmapRepository roadmapRepository,
                              StarRecordRepository starRecordRepository,
                              OutboxRepository outboxRepository,
                              StarEnhancementReview review,
                              SnapshotService snapshotService,
                              NcsReadRepository ncsReadRepository,
                              JobProfileReadRepository jobProfileReadRepository,
                              UserQuestGuidanceReadRepository guidanceReadRepository,
                              DashboardSnapshotRepository snapshotRepository,
                              ObjectMapper objectMapper,
                              @Value("${policy.optimistic-lock.max-retries}") int maxRetries,
                              @Value("${policy.certification.max-display-count}") int certMaxDisplayCount) {
        this.questRepository = questRepository;
        this.roadmapRepository = roadmapRepository;
        this.starRecordRepository = starRecordRepository;
        this.outboxRepository = outboxRepository;
        this.review = review;
        this.snapshotService = snapshotService;
        this.ncsReadRepository = ncsReadRepository;
        this.jobProfileReadRepository = jobProfileReadRepository;
        this.guidanceReadRepository = guidanceReadRepository;
        this.snapshotRepository = snapshotRepository;
        this.objectMapper = objectMapper;
        this.maxRetries = maxRetries;
        this.certMaxDisplayCount = certMaxDisplayCount;
    }

    @Transactional(readOnly = true)
    public QuestDetailDto getDetail(Long userId, Long questId) {
        Quest quest = questRepository.findById(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));

        Roadmap roadmap = roadmapRepository.findById(quest.getRoadmapId())
                .orElseThrow(() -> new RoadmapQueryService.RoadmapNotFoundException(quest.getRoadmapId()));
        RoadmapQueryService.validateOwnership(roadmap, userId);

        // NCS 단위 + 자격 조회 (DB에서만, NCS API 호출 금지 C-1)
        NcsUnitDto ncsUnit = null;
        List<CertDto> certifications = List.of();
        int moreCertificationCount = 0;
        if (quest.getNcsUnitCode() != null) {
            ncsUnit = ncsReadRepository.findUnitByCode(quest.getNcsUnitCode())
                    .map(e -> new NcsUnitDto(e.code(), e.name(), e.description()))
                    .orElse(null);
            List<CertDto> allCerts = ncsReadRepository.findCertificationsByUnitCode(quest.getNcsUnitCode()).stream()
                    .sorted(Comparator.comparing((NcsReadRepository.CertificationData c) ->
                                    !"필수".equals(c.unitType()))
                            .thenComparing(NcsReadRepository.CertificationData::certName))
                    .map(e -> new CertDto(e.certName()))
                    .toList();
            if (allCerts.size() > certMaxDisplayCount) {
                certifications = allCerts.subList(0, certMaxDisplayCount);
                moreCertificationCount = allCerts.size() - certMaxDisplayCount;
            } else {
                certifications = allCerts;
            }
        }

        // STAR 조회
        StarRecord record = starRecordRepository.findByQuestId(questId).orElse(null);
        String starVersion = review.savedVersion(userId, questId, record);
        StarDto star = record == null ? null
                : new StarDto(record.getSituation(), record.getTask(), record.getAction(), record.getResult());

        // axisCode -> axisName 매핑
        String axisName = resolveAxisName(roadmap.getJobCode(), roadmap.getProfileVersion(), quest.getAxisCode());
        String updatedAt = quest.getUpdatedAt() != null ? quest.getUpdatedAt().toString() : null;

        // 층2 오버레이: user_quest_guidance (D-2 병합 패턴과 동일)
        String guidance = quest.getGuidance();
        if (quest.getSkillCode() != null) {
            Map<String, String> overlay = guidanceReadRepository.findByRoadmapId(quest.getRoadmapId());
            if (overlay.containsKey(quest.getSkillCode())) {
                guidance = overlay.get(quest.getSkillCode());
            }
        }

        return new QuestDetailDto(quest.getId(), quest.getRoadmapId(), quest.getTitle(),
                quest.getAxisCode(), axisName, quest.getLevel(),
                quest.getStatus().toApiName(), quest.getSource().name(),
                quest.getOrderInLevel(), quest.getVersion(),
                ncsUnit, certifications, moreCertificationCount,
                quest.getCompletionCriteria(), guidance, star, updatedAt, starVersion);
    }

    /**
     * 퀘스트 완료 토글.
     * 사이드이펙트:
     *   1. QuestUnlockPolicy로 전체 퀘스트 LOCKED/OPEN 재계산
     *   2. dashboard_snapshot 재계산
     *
     * @return 컨트롤러가 응답을 조립할 수 있도록 결과를 반환한다.
     */
    @Transactional
    public ToggleResult toggleComplete(Long userId, Long questId, boolean completed,
                                       StarDto star) {
        Quest initialQuest = (star == null ? questRepository.findById(questId)
                : questRepository.findByIdForStarUpdate(questId))
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));

        Roadmap roadmap = roadmapRepository.findById(initialQuest.getRoadmapId())
                .orElseThrow(() -> new RoadmapQueryService.RoadmapNotFoundException(initialQuest.getRoadmapId()));
        RoadmapQueryService.validateOwnership(roadmap, userId);

        if (initialQuest.getStatus() == QuestStatus.LOCKED) {
            throw new QuestManageService.QuestLockedException(questId);
        }

        // star가 함께 왔으면 같은 트랜잭션에서 STAR 저장 먼저 처리
        Quest quest;
        if (star != null) {
            writeStar(userId, initialQuest, starRecordRepository.findByQuestId(questId).orElse(null), star);
            // STAR 저장이 version을 올릴 수 있으므로 최신 퀘스트를 다시 읽는다
            quest = questRepository.findById(questId)
                    .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));
        } else {
            quest = initialQuest;
        }

        // Bug B-2: completed=false일 때 STAR 존재 여부에 따라 PENDING 또는 OPEN
        QuestStatus newStatus;
        if (completed) {
            newStatus = QuestStatus.DONE;
        } else {
            newStatus = determineUncompleteStatus(questId);
        }
        Instant completedAt = completed ? Instant.now() : null;

        Quest updated = Quest.restore(
                quest.getId(), quest.getRoadmapId(), quest.getSkillCode(), quest.getAxisCode(),
                quest.getLevel(), quest.getOrderInLevel(), quest.getTitle(),
                quest.getCompletionCriteria(), quest.getNcsUnitCode(), quest.getGuidance(),
                quest.getSource(), newStatus, completedAt,
                quest.getVersion(), quest.getCreatedAt(), Instant.now()
        );

        questRepository.save(updated);

        // 사이드이펙트 1: QuestUnlockPolicy로 전체 퀘스트 상태 재계산
        List<Long> unlockedIds = recomputeQuestStatuses(roadmap);

        // 사이드이펙트 2: 스냅샷 재계산
        snapshotService.recalculate(quest.getRoadmapId());

        // 스냅샷 읽기
        DashboardSnapshotRepository.SnapshotData snapshot =
                snapshotRepository.findByRoadmapId(quest.getRoadmapId()).orElse(null);

        // 다음 퀘스트 (OPEN 상태 중 가장 낮은 레벨 순서)
        List<Quest> allQuests = questRepository.findByRoadmapId(quest.getRoadmapId());
        Quest nextQuest = allQuests.stream()
                .filter(q -> q.getStatus() == QuestStatus.OPEN)
                .min(Comparator.comparingInt(Quest::getLevel).thenComparingInt(Quest::getOrderInLevel))
                .orElse(null);

        // 현재 진행 중인 레벨
        int currentLevel = allQuests.stream()
                .filter(q -> q.getStatus() == QuestStatus.OPEN || q.getStatus() == QuestStatus.DONE)
                .mapToInt(Quest::getLevel)
                .max().orElse(1);

        // 저장된 퀘스트 다시 읽기 (version 갱신됨)
        Quest savedQuest = questRepository.findById(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));

        // axisCode -> axisName 매핑
        Map<String, String> axisNameMap = buildAxisNameMap(roadmap.getJobCode(), roadmap.getProfileVersion());

        // 레이더 파싱
        List<ToggleResult.RadarEntry> radar = parseRadar(snapshot, axisNameMap);

        return new ToggleResult(
                savedQuest.getId(), savedQuest.getStatus(), savedQuest.getVersion(),
                savedQuest.getCompletedAt(),
                unlockedIds,
                snapshot != null ? snapshot.completionRate() : BigDecimal.ZERO,
                snapshot != null ? snapshot.stage() : null,
                currentLevel,
                nextQuest != null ? new ToggleResult.NextQuest(nextQuest.getId(), nextQuest.getTitle()) : null,
                radar
        );
    }

    /**
     * completed=false 시 STAR 존재 여부에 따른 상태 결정 (Bug B-2).
     */
    private QuestStatus determineUncompleteStatus(Long questId) {
        Optional<StarRecord> starOpt = starRecordRepository.findByQuestId(questId);
        if (starOpt.isPresent()) {
            StarRecord star = starOpt.get();
            boolean hasContent = (star.getSituation() != null && !star.getSituation().isBlank())
                    || (star.getTask() != null && !star.getTask().isBlank())
                    || (star.getAction() != null && !star.getAction().isBlank())
                    || (star.getResult() != null && !star.getResult().isBlank());
            if (hasContent) {
                return QuestStatus.PENDING;
            }
        }
        return QuestStatus.OPEN;
    }

    /**
     * QuestUnlockPolicy를 사용하여 전체 퀘스트 LOCKED/OPEN 상태를 재계산한다.
     *
     * @return 새로 해금된 퀘스트 ID 목록
     */
    @Transactional
    public List<Long> recomputeQuestStatuses(Roadmap roadmap) {
        List<Quest> allQuests = questRepository.findByRoadmapId(roadmap.getId());

        JobProfileData profile = jobProfileReadRepository
                .findByJobCodeAndVersion(roadmap.getJobCode(), roadmap.getProfileVersion())
                .orElse(null);
        if (profile == null) return List.of();

        List<Prerequisite> prerequisites = parsePrerequisites(profile.prerequisites());

        List<QuestUnlockPolicy.StatusChange> changes =
                QuestUnlockPolicy.recompute(allQuests, prerequisites);

        List<Long> unlockedIds = new ArrayList<>();
        for (QuestUnlockPolicy.StatusChange change : changes) {
            Quest q = allQuests.stream()
                    .filter(quest -> quest.getId().equals(change.questId()))
                    .findFirst().orElse(null);
            if (q == null) continue;

            if (change.newStatus() == QuestStatus.OPEN) {
                unlockedIds.add(q.getId());
            }

            Quest changed = Quest.restore(q.getId(), q.getRoadmapId(), q.getSkillCode(), q.getAxisCode(),
                    q.getLevel(), q.getOrderInLevel(), q.getTitle(), q.getCompletionCriteria(),
                    q.getNcsUnitCode(), q.getGuidance(), q.getSource(), change.newStatus(), q.getCompletedAt(),
                    q.getVersion(), q.getCreatedAt(), Instant.now());
            questRepository.save(changed);
        }
        return unlockedIds;
    }

    private String resolveAxisName(String jobCode, int profileVersion, String axisCode) {
        return jobProfileReadRepository.findByJobCodeAndVersion(jobCode, profileVersion)
                .map(p -> {
                    try {
                        List<Map<String, String>> axes = objectMapper.readValue(
                                p.axes(), new com.fasterxml.jackson.core.type.TypeReference<>() {});
                        return axes.stream()
                                .filter(a -> axisCode.equals(a.get("axisCode")))
                                .map(a -> a.get("axisName"))
                                .findFirst()
                                .orElse(axisCode);
                    } catch (JsonProcessingException e) {
                        return axisCode;
                    }
                }).orElse(axisCode);
    }

    private Map<String, String> buildAxisNameMap(String jobCode, int profileVersion) {
        return jobProfileReadRepository.findByJobCodeAndVersion(jobCode, profileVersion)
                .map(p -> {
                    try {
                        List<Map<String, String>> axes = objectMapper.readValue(
                                p.axes(), new TypeReference<>() {});
                        return axes.stream().collect(Collectors.toMap(
                                a -> a.get("axisCode"), a -> a.get("axisName")));
                    } catch (JsonProcessingException e) {
                        return Collections.<String, String>emptyMap();
                    }
                }).orElse(Collections.emptyMap());
    }

    private List<ToggleResult.RadarEntry> parseRadar(DashboardSnapshotRepository.SnapshotData snapshot,
                                                      Map<String, String> axisNameMap) {
        if (snapshot == null || snapshot.radarJson() == null) return List.of();
        try {
            List<Map<String, Object>> radarRaw = objectMapper.readValue(
                    snapshot.radarJson(), new TypeReference<>() {});
            return radarRaw.stream().map(r -> {
                String axisCode = (String) r.get("axisCode");
                BigDecimal percent = r.get("percent") instanceof Number n
                        ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
                String axisName = axisNameMap.getOrDefault(axisCode, axisCode);
                return new ToggleResult.RadarEntry(axisCode, axisName, percent);
            }).toList();
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    private List<Prerequisite> parsePrerequisites(String prerequisitesJson) {
        if (prerequisitesJson == null || prerequisitesJson.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(prerequisitesJson, new TypeReference<>() {});
        } catch (JsonProcessingException e) {
            return List.of();
        }
    }

    // STAR 저장/갱신
    @Transactional
    public SaveStarResult saveStar(Long userId, Long questId,
                                   String situation, String task, String action, String result) {
        Quest quest = lockForStar(userId, questId);
        return writeStar(userId, quest, starRecordRepository.findByQuestId(questId).orElse(null),
                new StarDto(situation, task, action, result));
    }

    @Transactional
    public SaveStarResult applyEnhancement(Long userId, Long questId, UUID requestId,
                                            String baseVersion, StarDto current, StarDto reviewed) {
        var request = outboxRepository.findOwnedEnhancement(requestId, userId)
                .filter(r -> r.questId().equals(questId))
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));
        Quest quest = lockForStar(userId, questId);
        if (!quest.getRoadmapId().equals(request.roadmapId())) {
            throw new QuestManageService.QuestNotFoundException(questId);
        }
        StarRecord existing = starRecordRepository.findByQuestId(questId).orElse(null);
        String saved = review.savedVersion(userId, questId, existing);
        review.checkVersion(baseVersion, review.baseVersion(saved, requestId, current));
        review.verifyProposal(requestId, userId, questId, quest.getRoadmapId(), reviewed);
        return writeStar(userId, quest, existing, reviewed);
    }

    private Quest lockForStar(Long userId, Long questId) {
        Quest quest = questRepository.findByIdForStarUpdate(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));
        Roadmap roadmap = roadmapRepository.findById(quest.getRoadmapId())
                .orElseThrow(() -> new RoadmapQueryService.RoadmapNotFoundException(quest.getRoadmapId()));
        RoadmapQueryService.validateOwnership(roadmap, userId);
        if (quest.getStatus() == QuestStatus.LOCKED) {
            throw new QuestManageService.QuestLockedException(questId);
        }
        return quest;
    }

    private SaveStarResult writeStar(Long userId, Quest quest, StarRecord existing, StarDto input) {
        Long questId = quest.getId();
        String situation = input.situation(), task = input.task(), action = input.action(), result = input.result();
        if (existing != null && !userId.equals(existing.getUserId())) {
            throw new QuestManageService.QuestNotFoundException(questId);
        }
        if (existing != null) {
            // 조치 d: 중복 저장 스킵 — 4필드가 동일하면 star_record 쓰기를 건너뛴다
            if (!starFieldsMatch(existing, situation, task, action, result)) {
                existing.update(situation, task, action, result);
                starRecordRepository.save(existing);
            }
        } else {
            StarRecord record = StarRecord.create(questId, userId, situation, task, action, result);
            starRecordRepository.save(record);
        }

        // D-15: OPEN→PENDING when STAR has content, PENDING→OPEN when all empty
        boolean hasContent = (situation != null && !situation.isBlank())
                || (task != null && !task.isBlank())
                || (action != null && !action.isBlank())
                || (result != null && !result.isBlank());

        QuestStatus currentStatus = quest.getStatus();
        QuestStatus newStatus = currentStatus;
        if (currentStatus == QuestStatus.OPEN && hasContent) {
            newStatus = QuestStatus.PENDING;
        } else if (currentStatus == QuestStatus.PENDING && !hasContent) {
            newStatus = QuestStatus.OPEN;
        }

        if (newStatus != currentStatus) {
            Quest updated = Quest.restore(quest.getId(), quest.getRoadmapId(), quest.getSkillCode(),
                    quest.getAxisCode(), quest.getLevel(), quest.getOrderInLevel(), quest.getTitle(),
                    quest.getCompletionCriteria(), quest.getNcsUnitCode(), quest.getGuidance(), quest.getSource(),
                    newStatus, quest.getCompletedAt(), quest.getVersion(),
                    quest.getCreatedAt(), Instant.now());
            questRepository.save(updated);
        }

        // 저장 후 최신 상태를 읽어 반환
        Quest saved = questRepository.findById(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));
        return new SaveStarResult(saved.getStatus().toApiName(), saved.getVersion());
    }

    // STAR AI 보완 요청 -> Outbox 발행 -> 202
    @Transactional
    public EnhancementRequest requestAiEnhancement(Long userId, Long questId, StarDto input,
                                                    String locale, String style, String expectedStarVersion) {
        Quest quest = questRepository.findById(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));

        Roadmap roadmap = roadmapRepository.findById(quest.getRoadmapId())
                .orElseThrow(() -> new RoadmapQueryService.RoadmapNotFoundException(quest.getRoadmapId()));
        RoadmapQueryService.validateOwnership(roadmap, userId);

        if (quest.getStatus() == QuestStatus.LOCKED) {
            throw new QuestManageService.QuestLockedException(questId);
        }

        UUID eventId = UUID.randomUUID();
        String baseVersion = null;
        if (expectedStarVersion != null) {
            var saved = starRecordRepository.findByQuestId(questId).orElse(null);
            String version = review.savedVersion(userId, questId, saved);
            review.checkVersion(expectedStarVersion, version);
            baseVersion = review.baseVersion(version, eventId, input);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", eventId.toString());
        payload.put("questId", questId);
        payload.put("roadmapId", quest.getRoadmapId());
        payload.put("userId", userId);
        payload.put("skillCode", quest.getSkillCode());
        payload.put("star", Map.of(
                "situation", Objects.toString(input.situation(), ""),
                "task", Objects.toString(input.task(), ""),
                "action", Objects.toString(input.action(), ""),
                "result", Objects.toString(input.result(), "")
        ));
        if (locale != null) payload.put("locale", locale);
        if (style != null) payload.put("style", style);

        try {
            outboxRepository.save("StarRecord", String.valueOf(questId),
                    eventId, "AiEnhancementRequested", objectMapper.writeValueAsString(payload));
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize AI enhancement payload", e);
        }
        return new EnhancementRequest(eventId, baseVersion);
    }

    /**
     * 수렴 확인용: 현재 DB 상태로 ToggleResult를 조립한다.
     * 재시도 후에도 충돌이 지속되지만 목표 상태가 이미 달성된 경우 사용.
     */
    @Transactional(readOnly = true)
    public ToggleResult buildToggleResultFromCurrentState(Long userId, Long questId) {
        Quest quest = questRepository.findById(questId)
                .orElseThrow(() -> new QuestManageService.QuestNotFoundException(questId));

        Roadmap roadmap = roadmapRepository.findById(quest.getRoadmapId())
                .orElseThrow(() -> new RoadmapQueryService.RoadmapNotFoundException(quest.getRoadmapId()));

        DashboardSnapshotRepository.SnapshotData snapshot =
                snapshotRepository.findByRoadmapId(quest.getRoadmapId()).orElse(null);

        List<Quest> allQuests = questRepository.findByRoadmapId(quest.getRoadmapId());
        Quest nextQuest = allQuests.stream()
                .filter(q -> q.getStatus() == QuestStatus.OPEN || q.getStatus() == QuestStatus.PENDING)
                .min(Comparator.comparingInt(Quest::getLevel).thenComparingInt(Quest::getOrderInLevel))
                .orElse(null);

        int currentLevel = allQuests.stream()
                .filter(q -> q.getStatus() == QuestStatus.OPEN || q.getStatus() == QuestStatus.DONE
                        || q.getStatus() == QuestStatus.PENDING)
                .mapToInt(Quest::getLevel)
                .max().orElse(1);

        Map<String, String> axisNameMap = buildAxisNameMap(roadmap.getJobCode(), roadmap.getProfileVersion());
        List<ToggleResult.RadarEntry> radar = parseRadar(snapshot, axisNameMap);

        return new ToggleResult(
                quest.getId(), quest.getStatus(), quest.getVersion(),
                quest.getCompletedAt(),
                List.of(),
                snapshot != null ? snapshot.completionRate() : BigDecimal.ZERO,
                snapshot != null ? snapshot.stage() : null,
                currentLevel,
                nextQuest != null ? new ToggleResult.NextQuest(nextQuest.getId(), nextQuest.getTitle()) : null,
                radar
        );
    }

    /**
     * 조치 d: STAR 4필드가 기존 레코드와 동일한지 비교 (trim, null≡blank 동일 취급).
     */
    private boolean starFieldsMatch(StarRecord record, String situation, String task,
                                     String action, String result) {
        return normalizedEquals(record.getSituation(), situation)
                && normalizedEquals(record.getTask(), task)
                && normalizedEquals(record.getAction(), action)
                && normalizedEquals(record.getResult(), result);
    }

    private boolean normalizedEquals(String a, String b) {
        String na = normalizeField(a);
        String nb = normalizeField(b);
        return java.util.Objects.equals(na, nb);
    }

    private String normalizeField(String s) {
        if (s == null) return null;
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    // ===== DTOs =====
    public record QuestDetailDto(Long questId, Long roadmapId, String title,
                                 String axisCode, String axisName, int level,
                                 String status, String source, int order, long version,
                                 NcsUnitDto ncsUnit, List<CertDto> certifications,
                                 int moreCertificationCount,
                                 String completionCriteria, String guidance,
                                 StarDto star, String updatedAt, String starVersion) {}
    public record NcsUnitDto(String code, String name, String description) {}
    public record CertDto(String name) {}
    public record StarDto(String situation, String task, String action, String result) {}

    public record EnhancementRequest(UUID id, String baseVersion) {}

    public record SaveStarResult(String status, long version) {}

    public record ToggleResult(Long questId, QuestStatus newStatus, long newVersion,
                               Instant completedAt, List<Long> unlockedQuestIds,
                               BigDecimal completionRate, String stage,
                               int currentLevel, NextQuest nextQuest,
                               List<RadarEntry> radar) {
        public record NextQuest(Long questId, String title) {}
        public record RadarEntry(String axisCode, String axisName, BigDecimal percent) {}
    }
}
