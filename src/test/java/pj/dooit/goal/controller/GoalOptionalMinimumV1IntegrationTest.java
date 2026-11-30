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
        "spring.datasource.url=jdbc:h2:mem:goal-optional-minimum;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GoalOptionalMinimumV1IntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JwtTokenService tokens;
    @MockitoBean MailService mailService;

    @Test
    void migrationDraftRelaxesOnlyMinimumColumnsAndPreservesExistingValuesInMemory() throws Exception {
        try (var db = java.sql.DriverManager.getConnection("jdbc:h2:mem:optional_minimum_migration;MODE=MySQL");
             var sql = db.createStatement()) {
            sql.execute("CREATE TABLE GOAL_PLAN_VERSION (ID BIGINT PRIMARY KEY, MINIMUM_ACTION_TEXT VARCHAR(500) NOT NULL)");
            sql.execute("CREATE TABLE GOAL_PLAN_OCCURRENCE (ID BIGINT PRIMARY KEY, SNAPSHOT_MINIMUM_ACTION_TEXT VARCHAR(500) NOT NULL)");
            sql.execute("INSERT INTO GOAL_PLAN_VERSION VALUES (1, 'existing minimum')");
            sql.execute("INSERT INTO GOAL_PLAN_OCCURRENCE VALUES (1, 'historical minimum')");
            String draft = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "docs/db/migrations/20261122_optional_goal_plan_minimum_action.sql"));
            String statements = draft.lines().filter(line -> !line.stripLeading().startsWith("--"))
                    .collect(java.util.stream.Collectors.joining("\n"));
            for (String statement : statements.split(";")) if (!statement.isBlank()) sql.execute(statement);
            sql.execute("INSERT INTO GOAL_PLAN_VERSION VALUES (2, NULL)");
            sql.execute("INSERT INTO GOAL_PLAN_OCCURRENCE VALUES (2, NULL)");
            try (var row = sql.executeQuery("SELECT MINIMUM_ACTION_TEXT FROM GOAL_PLAN_VERSION WHERE ID=1")) {
                row.next(); org.junit.jupiter.api.Assertions.assertEquals("existing minimum", row.getString(1));
            }
            try (var row = sql.executeQuery("SELECT SNAPSHOT_MINIMUM_ACTION_TEXT FROM GOAL_PLAN_OCCURRENCE WHERE ID=1")) {
                row.next(); org.junit.jupiter.api.Assertions.assertEquals("historical minimum", row.getString(1));
            }
        }
    }

    @Test
    void omittedAndNullCreateRoundTripThroughDatabaseAndSnapshot() throws Exception {
        for (String minimum : new String[]{"", ",\"minimumAction\":null"}) {
            String token = token();
            long id = create(token, minimum);
            mvc.perform(get("/api/v1/goal-plans/{id}", id).header("Authorization", "Bearer " + token))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.minimumAction").value(nullValue()));
            occurrence(token, LocalDate.now(Constant.ZONE))
                    .andExpect(jsonPath("$.data[0].snapshotMinimumActionText").value(nullValue()))
                    .andExpect(jsonPath("$.data[0].snapshotStandardActionText").value("행동 한 문장"));
        }
    }

    @Test
    void suppliedMinimumStillRequiresValidTextAmountAndMinutesOnCreateAndUpdate() throws Exception {
        String token = token();
        long id = create(token, "");
        for (String minimum : new String[]{"{}", "{\"text\":\" \"}", "{\"text\":null}",
                "{\"text\":\"" + "x".repeat(501) + "\"}",
                "{\"text\":\"최소\",\"targetAmount\":\"" + "x".repeat(101) + "\"}",
                "{\"text\":\"최소\",\"estimatedMinutes\":0}",
                "{\"text\":\"최소\",\"estimatedMinutes\":1441}"}) {
            String body = body(",\"minimumAction\":" + minimum);
            mvc.perform(post("/api/v1/goal-plans").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
            mvc.perform(patch("/api/v1/goal-plans/{id}", id).header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isBadRequest());
        }
    }

    @Test
    void fullReplacementOmissionAndNullRemoveMinimumWithoutRewritingHistoricalSnapshot() throws Exception {
        for (String removal : new String[]{"", ",\"minimumAction\":null"}) {
            String token = token();
            long plan = create(token, ",\"minimumAction\":{\"text\":\"기존 최소\",\"targetAmount\":\"1개\",\"estimatedMinutes\":1}");
            LocalDate yesterday = LocalDate.now(Constant.ZONE).minusDays(1);
            String old = occurrence(token, yesterday).andReturn().getResponse().getContentAsString();
            long oldId = number(old, "$.data[0].id");
            mvc.perform(patch("/api/v1/goal-plans/{id}", plan).header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON).content(body(removal)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.currentVersion").value(2))
                    .andExpect(jsonPath("$.data.minimumAction").value(nullValue()));
            occurrence(token, yesterday).andExpect(jsonPath("$.data[0].snapshotMinimumActionText").value("기존 최소"))
                    .andExpect(jsonPath("$.data[0].planVersion").value(1));
            result(token, oldId, "MINIMUM", null).andExpect(status().isOk());
            String current = occurrence(token, LocalDate.now(Constant.ZONE))
                    .andExpect(jsonPath("$.data[0].snapshotMinimumActionText").value(nullValue()))
                    .andReturn().getResponse().getContentAsString();
            result(token, number(current, "$.data[0].id"), "MINIMUM", null).andExpect(status().isBadRequest());
        }
    }

    @Test
    void unconfiguredOccurrenceRejectsMinimumAndKeepsResultsRestVersionsOwnersAndTaskUnknown() throws Exception {
        String token = token();
        create(token, "");
        LocalDate today = LocalDate.now(Constant.ZONE);
        String row = occurrence(token, today).andReturn().getResponse().getContentAsString();
        long id = number(row, "$.data[0].id"), version = number(row, "$.data[0].occurrenceVersion");
        long task = number(row, "$.data[0].linkedTaskId");
        mvc.perform(get("/api/v1/tasks/{id}", task).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("행동 한 문장"))
                .andExpect(jsonPath("$.data.description").value("기본: 행동 한 문장"));
        result(token, id, "MINIMUM", version).andExpect(status().isBadRequest());
        occurrence(token, today).andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].result").value(nullValue()));
        result(token(), id, "MINIMUM", version).andExpect(status().isNotFound());
        result(token, id, "MINIMUM", version + 1).andExpect(status().isConflict());
        result(token, id, "STANDARD", version).andExpect(status().isOk());
        result(token, id, "MINIMUM", null).andExpect(status().isBadRequest());
        occurrence(token, today).andExpect(jsonPath("$.data[0].result.actionVariant").value("STANDARD"));
        mvc.perform(delete("/api/v1/goal-plan-occurrences/{id}/result", id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/goal-plan-occurrences/{id}/rest", id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        result(token, id, "MINIMUM", null).andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/goal-plan-occurrences/{id}/rest", id).header("Authorization", "Bearer " + token))
                .andExpect(status().isOk());
        mvc.perform(patch("/api/v1/tasks/{id}/done", task).header("Authorization", "Bearer " + token)).andExpect(status().isOk());
        occurrence(token, today).andExpect(jsonPath("$.data[0].result.actionVariant").value("UNKNOWN"));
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
