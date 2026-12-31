package pj.dooit.goal.controller;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import pj.dooit.Constant;
import pj.dooit.auth.service.JwtTokenService;
import pj.dooit.mail.MailService;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;

import java.time.LocalDate;

import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.batch.job.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:task-occurrence-read;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TaskGoalPlanOccurrenceReadIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JwtTokenService tokens;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;
    @MockitoBean MailService mailService;

    @Test
    void authenticationOwnershipOrdinaryAndCorruptLinks() throws Exception {
        mvc.perform(get("/api/v1/tasks/1/goal-plan-occurrence")).andExpect(status().isUnauthorized());
        String token = token();
        create(token, "");
        String row = occurrence(token, LocalDate.now(Constant.ZONE)).andReturn().getResponse().getContentAsString();
        long task = number(row, "$.data[0].linkedTaskId");
        long id = number(row, "$.data[0].id");
        read(token(), task).andExpect(status().isNotFound());
        read(token, Long.MAX_VALUE).andExpect(status().isNotFound());
        jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET LINKED_TASK_ID=NULL WHERE ID=?", id);
        var before = rows();
        read(token, task).andExpect(status().isOk()).andExpect(jsonPath("$.data").value(nullValue()));
        org.junit.jupiter.api.Assertions.assertEquals(before, rows());
        jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET LINKED_TASK_ID=? WHERE ID=?", task, id);
        User foreign = users.save(new User(java.util.UUID.randomUUID() + "@example.com", "encoded", "다른 사용자"));
        var owner = jdbc.queryForObject("SELECT OWNER_USER_ID FROM GOAL_PLAN_OCCURRENCE WHERE ID=?", Long.class, id);
        jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET OWNER_USER_ID=? WHERE ID=?", foreign.getId(), id);
        before = rows();
        read(token, task).andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertEquals(before, rows());
        jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET OWNER_USER_ID=? WHERE ID=?", owner, id);
        long plan = number(row, "$.data[0].planId");
        jdbc.update("UPDATE GOAL_PLAN SET OWNER_USER_ID=? WHERE ID=?", foreign.getId(), plan);
        read(token, task).andExpect(status().isNotFound());
        jdbc.update("UPDATE GOAL_PLAN SET OWNER_USER_ID=? WHERE ID=?", owner, plan);
        String other = occurrence(token, LocalDate.now(Constant.ZONE).plusDays(1)).andReturn().getResponse().getContentAsString();
        jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET LINKED_TASK_ID=? WHERE ID=?", task, number(other, "$.data[0].id"));
        before = rows();
        read(token, task).andExpect(status().isNotFound());
        org.junit.jupiter.api.Assertions.assertEquals(before, rows());
    }

    @Test
    void storedProjectionIsDateFreeAndNeverChangesAnyTaskOccurrenceOrResultRow() throws Exception {
        for (String state : new String[]{"PENDING", "RESTED", "STANDARD", "MINIMUM", "UNKNOWN"}) {
            for (String planStatus : new String[]{"ACTIVE", "PAUSED", "ARCHIVED"}) {
                String token = token();
                String standard = "평소" + "가".repeat(498);
                String minimum = state.equals("MINIMUM") ? "작게" + "나".repeat(498) : null;
                String next = planStatus.equals("PAUSED") ? null : "다음" + "다".repeat(298);
                String body = body(minimum == null ? "" : ",\"minimumAction\":{\"text\":\"" + minimum + "\"}")
                        .replace("행동 한 문장", standard);
                if (next != null) body = body.substring(0, body.length() - 1) + ",\"nextAction\":\"" + next + "\"}";
                mvc.perform(post("/api/v1/goal-plans").header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated());
                String row = occurrence(token, LocalDate.now(Constant.ZONE)).andReturn().getResponse().getContentAsString();
                long id = number(row, "$.data[0].id"), task = number(row, "$.data[0].linkedTaskId");
                if (state.equals("RESTED")) {
                    mvc.perform(put("/api/v1/goal-plan-occurrences/{id}/rest", id).header("Authorization", "Bearer " + token))
                            .andExpect(status().isOk());
                } else if (state.equals("UNKNOWN")) {
                    mvc.perform(patch("/api/v1/tasks/{id}/done", task).header("Authorization", "Bearer " + token))
                            .andExpect(status().isOk());
                } else if (!state.equals("PENDING")) result(token, id, state, null).andExpect(status().isOk());
                jdbc.update("UPDATE GOAL_PRACTICE_RESULT SET PRACTICED_AT=?, PRACTICED_TIME_ZONE=?, ACCOMPLISHED_NOTE=? WHERE OCCURRENCE_ID=?",
                        java.time.LocalDateTime.of(2020, 1, 3, 14, 25, 36), "America/New_York", "실제로 수행한 내용" + "라".repeat(900), id);
                // Capture the established DTO including result timestamps and versions before changing only fixture history.
                java.util.Map<String, Object> expected = JsonPath.read(occurrence(token, LocalDate.now(Constant.ZONE))
                        .andReturn().getResponse().getContentAsString(), "$.data[0]");
                LocalDate historical = LocalDate.of(2020, 1, 2);
                long plan = number(row, "$.data[0].planId");
                jdbc.update("UPDATE GOAL_PLAN SET STATUS=? WHERE ID=?", planStatus, plan);
                jdbc.update("UPDATE GOAL_PLAN_OCCURRENCE SET SERVICE_DATE=?, SNAPSHOT_NOTIFY_AT_TIME='09:30:00' WHERE ID=?", historical, id);
                jdbc.update("UPDATE TASK SET TITLE=?, TARGET_DATE=NULL WHERE ID=?", "최소처럼 보이는 옛 제목", task);
                expected.put("serviceDate", historical.toString());
                expected.put("notificationKey", "goal-plan:" + plan + ":" + historical);
                expected.put("scheduledNotificationAt", state.equals("PENDING") && planStatus.equals("ACTIVE") ? "2020-01-02T09:30:00" : null);
                var before = rows();
                for (int repeat = 0; repeat < 2; repeat++) {
                    String response = read(token, task).andExpect(status().isOk())
                            .andExpect(jsonPath("$.data.snapshotStandardActionText").value(standard))
                            .andExpect(jsonPath("$.data.snapshotMinimumActionText").value(minimum == null ? nullValue() : org.hamcrest.Matchers.is(minimum)))
                            .andExpect(jsonPath("$.data.snapshotNextAction").value(next == null ? nullValue() : org.hamcrest.Matchers.is(next)))
                            .andReturn().getResponse().getContentAsString();
                    org.junit.jupiter.api.Assertions.assertEquals(expected, (Object) JsonPath.read(response, "$.data"));
                }
                org.junit.jupiter.api.Assertions.assertEquals(before, rows());
            }
        }
    }

    @Test
    void readQueriesHaveNoLockAndAssemblerUsesReadOnlyTransaction() throws Exception {
        var query = pj.dooit.goal.repository.GoalPlanOccurrenceRepository.class.getMethod("findAllForTaskRead", Long.class);
        org.junit.jupiter.api.Assertions.assertNull(query.getAnnotation(org.springframework.data.jpa.repository.Lock.class));
        org.junit.jupiter.api.Assertions.assertTrue(query.getAnnotation(org.springframework.data.jpa.repository.Query.class).value().contains("linkedTaskId"));
        var result = pj.dooit.goal.repository.GoalPracticeResultRepository.class.getMethod("findByOccurrenceId", Long.class);
        org.junit.jupiter.api.Assertions.assertNull(result.getAnnotation(org.springframework.data.jpa.repository.Lock.class));
        var task = pj.dooit.task.repository.TaskRepository.class.getMethod("existsByIdAndOwnerIdAndScope", Long.class, Long.class, pj.dooit.common.domain.ResourceScope.class);
        org.junit.jupiter.api.Assertions.assertNull(task.getAnnotation(org.springframework.data.jpa.repository.Lock.class));
        var method = pj.dooit.goal.service.TaskGoalPlanOccurrenceReadService.class.getMethod("getForOwner", Long.class, User.class);
        org.junit.jupiter.api.Assertions.assertTrue(method.getAnnotation(org.springframework.transaction.annotation.Transactional.class).readOnly());
    }

    private java.util.List<Object> rows() {
        // All columns, all rows: covers counts, versions, timestamps, legacy titles and unexpected materialization.
        return java.util.List.of(jdbc.queryForList("SELECT * FROM TASK ORDER BY ID"),
                jdbc.queryForList("SELECT * FROM GOAL_PLAN_OCCURRENCE ORDER BY ID"),
                jdbc.queryForList("SELECT * FROM GOAL_PRACTICE_RESULT ORDER BY OCCURRENCE_ID"));
    }

    private ResultActions read(String token, long task) throws Exception {
        return mvc.perform(get("/api/v1/tasks/{id}/goal-plan-occurrence", task).header("Authorization", "Bearer " + token));
    }

    private String token() {
        return tokens.createAccessToken(users.save(new User(java.util.UUID.randomUUID() + "@example.com", "encoded", "사용자"))).tokenValue();
    }

    private String body(String minimum) {
        return "{\"name\":\"계획\",\"schedule\":{\"startDate\":\"" + LocalDate.now(Constant.ZONE).minusDays(2)
                + "\",\"days\":[\"MO\",\"TU\",\"WE\",\"TH\",\"FR\",\"SA\",\"SU\"]},\"standardAction\":{\"text\":\"행동 한 문장\"}" + minimum + "}";
    }

    private long create(String token, String minimum) throws Exception {
        String response = mvc.perform(post("/api/v1/goal-plans").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content(body(minimum))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return number(response, "$.data.id");
    }

    private ResultActions occurrence(String token, LocalDate date) throws Exception {
        return mvc.perform(get("/api/v1/goal-plan-occurrences").header("Authorization", "Bearer " + token)
                .param("from", date.toString()).param("to", date.toString())).andExpect(status().isOk());
    }

    private ResultActions result(String token, long id, String variant, Long version) throws Exception {
        return mvc.perform(put("/api/v1/goal-plan-occurrences/{id}/result", id).header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"actionVariant\":\"" + variant
                        + "\",\"practicedAt\":\"" + LocalDate.now(Constant.ZONE) + "T09:00:00\""
                        + (version == null ? "" : ",\"occurrenceVersion\":" + version) + "}"));
    }

    private long number(String json, String path) { return ((Number) JsonPath.read(json, path)).longValue(); }
}
