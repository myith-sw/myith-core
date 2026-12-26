package com.myith.core.application.roadmap;

import com.myith.core.application.port.DiagnosisRepository;
import com.myith.core.application.port.JobProfileReadRepository;
import com.myith.core.application.port.ProcessedEventRepository;
import com.myith.core.application.port.RoadmapRepository;
import com.myith.core.application.port.UserCompetencyReadRepository;
import com.myith.core.domain.roadmap.GenerationState;
import com.myith.core.domain.roadmap.Roadmap;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** 이벤트 선점과 로드맵 조립은 함께 커밋한다. 복구 작업은 로드맵마다 독립적이다. */
@Service
public class WorkerEventService {
    private final ProcessedEventRepository events;
    private final RoadmapRepository roadmaps;
    private final JobProfileReadRepository profiles;
    private final DiagnosisRepository diagnoses;
    private final UserCompetencyReadRepository competencies;
    private final RoadmapCreateService creator;
    private final ApplicationEventPublisher publisher;
    private final int maxRetries;

    public WorkerEventService(ProcessedEventRepository events, RoadmapRepository roadmaps,
                              JobProfileReadRepository profiles, DiagnosisRepository diagnoses,
                              UserCompetencyReadRepository competencies, RoadmapCreateService creator,
                              ApplicationEventPublisher publisher,
                              @Value("${policy.consistency.max-retries}") int maxRetries) {
        this.events = events;
        this.roadmaps = roadmaps;
        this.profiles = profiles;
        this.diagnoses = diagnoses;
        this.competencies = competencies;
        this.creator = creator;
        this.publisher = publisher;
        this.maxRetries = maxRetries;
    }

    @Transactional
    public void competencyExtracted(UUID eventId, long roadmapId) {
        if (events.claim(eventId) == 0) return;
        lockedAnalyzing(roadmapId).ifPresent(roadmap -> assemble(roadmap, false));
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recover(long roadmapId, Instant cutoff) {
        // 스캔 시점과 락 획득 사이에 다른 인스턴스가 처리했을 수 있다.
        lockedAnalyzing(roadmapId)
                .filter(roadmap -> roadmap.getUpdatedAt().isBefore(cutoff))
                .ifPresent(roadmap -> {
                    roadmap.incrementRetry();
                    assemble(roadmap, true);
                });
    }

    private Optional<Roadmap> lockedAnalyzing(long id) {
        return roadmaps.findByIdForUpdate(id)
                .filter(roadmap -> roadmap.getGenerationState() == GenerationState.ANALYZING);
    }

    private void assemble(Roadmap roadmap, boolean recovery) {
        Long id = roadmap.getId();
        var profile = profiles.findByJobCodeAndVersion(roadmap.getJobCode(), roadmap.getProfileVersion());
        if (profile.isEmpty()) {
            roadmap.markFailed();
            roadmaps.save(roadmap);
            publisher.publishEvent(new GenerationFinished(id, false));
            return;
        }

        var assessment = competencies.findByRoadmapId(id);
        // 빈 결과도 추출이 끝났다는 이벤트다. 이벤트를 못 받은 복구 경로만 더 기다린다.
        if (recovery && assessment.isEmpty() && roadmap.getRetryCount() < maxRetries) {
            roadmaps.save(roadmap);
            return;
        }

        var answers = diagnoses.findByRoadmapId(id).stream()
                .map(d -> new RoadmapCreateService.AnswerDto(d.getSkillCode(), d.getMastery()))
                .toList();
        creator.assembleAndSnapshot(roadmap, profile.get(), answers, assessment);
        publisher.publishEvent(new GenerationFinished(id, true));
    }

    @Transactional
    public boolean jobProfileBuilt(UUID eventId) {
        return events.claim(eventId) == 1;
    }

    @Transactional
    public void enhancementCompleted(UUID eventId, Long roadmapId, String requestId, String payload) {
        if (events.claim(eventId) == 0) return;
        publisher.publishEvent(new EnhancementReceived(roadmapId, requestId, payload));
    }

    public record GenerationFinished(long roadmapId, boolean ready) {}
    public record EnhancementReceived(Long roadmapId, String requestId, String payload) {}
}
