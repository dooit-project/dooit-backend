package pj.dooit.task.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import pj.dooit.Constant;
import pj.dooit.batch.domain.TaskMailRow;
import pj.dooit.goal.ai.GoalDraftProperties;
import pj.dooit.goal.ai.GoalJourneySummaryProvider;
import pj.dooit.goal.dto.GoalCreateRequest;
import pj.dooit.goal.dto.GoalJourneySummaryRequest;
import pj.dooit.goal.service.GoalJourneyService;
import pj.dooit.goal.service.GoalService;
import pj.dooit.task.dto.TaskNotificationCandidateResponse;
import pj.dooit.task.dto.TaskResponse;
import pj.dooit.task.service.TaskService;
import pj.dooit.user.domain.User;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TaskImagePrivacyIntegrationTest extends TaskImageFixture {
    @Autowired TaskService tasks;
    @Autowired GoalService goals;
    @Autowired GoalJourneyService journeys;
    @Autowired GoalDraftProperties properties;
    @MockitoBean GoalJourneySummaryProvider provider;

    @Test
    void movedPhotoStaysOutOfPublicFeedMailAndSummaryProvider() throws Exception {
        User owner = user();
        String a = token(owner);
        LocalDate day = LocalDate.now(Constant.ZONE).plusDays(1);
        long photo = id(call(a, upload(key(), image("png", 1, 1), "private-note"), 201));
        long ordinary = id(call(a, json(post(TASKS), Map.of("title", "ordinary", "allDay", false)), 201));
        long goal = goals.create(new GoalCreateRequest("goal", null, null, null, null), owner).id();
        for (long id : List.of(photo, ordinary)) {
            String title = "ordinary";
            if (id == photo) {
                title = "private";
            }
            String path = TASKS + "/" + id;
            call(a, patch(path + "/today").param("date", day.toString()), 200);
            call(a, json(put(path), Map.of("title", title, "description", title + "-note", "type", "TODO",
                    "startAt", day + "T12:00:00", "allDay", false, "notificationEnabled", true)), 200);
            call(a, json(put(path + "/goal-link"), Map.of("goalId", goal)), 200);
        }
        JsonNode feed = call(a, post("/api/v1/calendar-feed/token"), 200);
        String ics = mvc.perform(get(feed.path("feedPath").asString())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(ics).contains("SUMMARY:ordinary").doesNotContain("private", "UID:task-" + photo + "@");
        List<TaskResponse> today = tasks.getTodayTasksForOwner(day, owner);
        assertThat(today).hasSize(2);
        assertThat(TaskMailRow.from(today)).extracting(TaskMailRow::title).containsExactly("ordinary");
        assertThat(tasks.getNotificationCandidatesForOwner(day, day, owner))
                .filteredOn(candidate -> candidate.taskId() == photo)
                .extracting(TaskNotificationCandidateResponse::suppressLocalNotification).containsExactly(false);
        for (long id : List.of(photo, ordinary)) {
            call(a, patch(TASKS + "/" + id + "/done").param("completedAt", day + "T13:00:00"), 200);
        }
        String version = journeys.get(goal, day, day, null, null, 100, owner).journeyVersion();
        when(provider.select(any())).thenAnswer(invocation -> {
            GoalJourneySummaryProvider.Context context = invocation.getArgument(0);
            assertThat(context.summary().oneOffCompletionCount()).isOne();
            assertThat(context.evidence()).extracting(GoalJourneySummaryProvider.Evidence::note)
                    .containsExactly("ordinary-note");
            return new GoalJourneySummaryProvider.Selection(List.of(0));
        });
        properties.setEnabled(true);
        try {
            String summary = mvc.perform(json(post("/api/v1/goals/" + goal + "/journey-summary"),
                            new GoalJourneySummaryRequest(day, day, null, version)).header("Authorization", "Bearer " + a))
                    .andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                    .andReturn().getResponse().getContentAsString();
            assertThat(summary).doesNotContain("private");
            verify(provider).select(any());
        } finally {
            properties.setEnabled(false);
        }
        call(a, get(TASKS + "/" + photo + "/image"), 200);
    }
}
