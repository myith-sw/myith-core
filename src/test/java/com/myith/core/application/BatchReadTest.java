package com.myith.core.application;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.myith.core.application.dashboard.DashboardQueryService;
import com.myith.core.application.dashboard.SnapshotService;
import com.myith.core.application.port.*;
import com.myith.core.application.roadmap.JobQueryService;
import com.myith.core.domain.dashboard.AxisAggregator;
import com.myith.core.domain.dashboard.GrowthStagePolicy;
import com.myith.core.domain.roadmap.*;
import com.myith.core.domain.star.StarRecord;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BatchReadTest {
    private final QuestRepository quests = mock(QuestRepository.class);
    private final DashboardSnapshotRepository snapshots = mock(DashboardSnapshotRepository.class);
    private final RoadmapRepository roadmaps = mock(RoadmapRepository.class);
    private final StarRecordRepository stars = mock(StarRecordRepository.class);
    private final NcsReadRepository units = mock(NcsReadRepository.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final DashboardQueryService dashboard =
            new DashboardQueryService(roadmaps, quests, snapshots, stars, units, mapper);

    private Quest quest(long id, QuestStatus status, String unit) {
        Quest q = Quest.createSkillQuest(42L, "git", "tools", 1, (int) id, "Git", "", unit, "", status);
        q.setId(id);
        return q;
    }

    @Test
    void cardsRetainOriginalOrderAndSkipMissingStarOrUnit() {
        when(roadmaps.findById(42L)).thenReturn(Optional.of(Roadmap.create(1L, "server", 1, GenerationState.READY)));
        when(quests.findByRoadmapId(42L)).thenReturn(List.of(
                quest(3, QuestStatus.DONE, "A"), quest(2, QuestStatus.OPEN, "B"),
                quest(5, QuestStatus.DONE, "A"), quest(7, QuestStatus.DONE, "C"), quest(1, QuestStatus.DONE, null)));
        when(stars.findByUserAndQuests(1L, List.of(3L, 5L, 7L, 1L))).thenReturn(List.of(
                StarRecord.create(1L, 1L, "S", "T", "A", "R"),
                StarRecord.create(5L, 1L, "S", "T", "A", "R"),
                StarRecord.create(3L, 1L, "S", "T", "A", "R")));
        when(units.findNamesByCodes(List.of("A"))).thenReturn(Map.of("A", "단위 A"));

        var cards = dashboard.getDashboard(1L, 42L).experienceCards();
        assertEquals(List.of(3L, 5L, 1L), cards.stream().map(DashboardQueryService.ExperienceCardDto::questId).toList());
        assertEquals("단위 A", cards.getFirst().ncsUnitName());
        assertNull(cards.getLast().ncsUnitName());
        verify(stars).findByUserAndQuests(1L, List.of(3L, 5L, 7L, 1L));
        verify(units).findNamesByCodes(List.of("A"));
        verifyNoMoreInteractions(stars, units);
    }

    @Test
    void emptyDashboardSkipsCardQueries() {
        when(roadmaps.findById(42L)).thenReturn(Optional.of(Roadmap.create(1L, "server", 1, GenerationState.READY)));
        assertTrue(dashboard.getDashboard(1L, 42L).experienceCards().isEmpty());
        verifyNoInteractions(stars, units);
    }

    @Test
    void jobListReadsOnlyLatestAxesAndChecksMissingCodesInOneBatch() {
        JobReadRepository jobs = mock(JobReadRepository.class);
        JobProfileReadRepository profiles = mock(JobProfileReadRepository.class);
        OutboxRepository outbox = mock(OutboxRepository.class);
        when(jobs.findAllOrderByCategoryAndName()).thenReturn(List.of(
                new JobReadRepository.JobData("server", "서버", "dev", "개발", ""),
                new JobReadRepository.JobData("app", "앱", "dev", "개발", ""),
                new JobReadRepository.JobData("web", "웹", "dev", "개발", "")));
        when(profiles.findLatestAxes(List.of("server", "app", "web")))
                .thenReturn(Map.of("server", "[{\"axisName\":\"API\"}]"));
        when(outbox.recentAggregateIds(eq(List.of("app", "web")), eq("JobProfileBuildRequested"), any()))
                .thenReturn(Set.of("app"));
        var rows = new JobQueryService(jobs, profiles, outbox, mapper).getJobList().getFirst().jobs();
        assertEquals(List.of("API"), rows.getFirst().keywords());
        assertFalse(rows.getLast().available());
        verify(profiles).findLatestAxes(List.of("server", "app", "web"));
        verify(outbox).recentAggregateIds(eq(List.of("app", "web")), eq("JobProfileBuildRequested"), any());
        verify(outbox).save(eq("Job"), eq("web"), any(), eq("JobProfileBuildRequested"), any());
        verifyNoMoreInteractions(profiles, outbox);
    }

    @Test
    void recalculateUsesSameSnapshotForStageAndVersion() {
        var stages = mock(GrowthStagePolicy.class);
        when(stages.determine(BigDecimal.ZERO)).thenReturn("시작");
        when(snapshots.findByRoadmapId(42L)).thenReturn(Optional.of(
                new DashboardSnapshotRepository.SnapshotData(42L, BigDecimal.ONE, "시작", "성장", "[]", 4)));
        new SnapshotService(quests, snapshots, stages, mock(AxisAggregator.class), mapper).recalculate(42L);
        verify(snapshots).findByRoadmapId(42L);
        verify(snapshots).save(42L, BigDecimal.ZERO, "시작", "성장", "[]", 5);
    }
}
