package pj.dooit.task.controller;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import pj.dooit.user.domain.User;
import tools.jackson.databind.JsonNode;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@TestPropertySource(properties =
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=pj.dooit.task.controller.TaskImageIntegrationTest$Sql")
class TaskImageIntegrationTest extends TaskImageFixture {
    @Autowired TransactionTemplate transactions;

    public static class Sql implements StatementInspector {
        static final ThreadLocal<List<String>> statements = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            if (statements.get() != null) {
                statements.get().add(sql.toLowerCase(Locale.ROOT));
            }
            return sql;
        }
    }

    @Test
    void independentLoginsSeeSameImagesAndCurrentStateWithoutLoadingImagesInLists() throws Exception {
        String email = key() + "@example.com";
        Map<String, String> credentials = Map.of("email", email, "password", "test12345");
        long owner = id(call(null, json(post(AUTH + "/register"),
                Map.of("email", email, "password", "test12345", "displayName", "owner")), 201));
        JsonNode first = call(null, json(post(AUTH + "/login"), credentials), 200);
        JsonNode second = call(null, json(post(AUTH + "/login"), credentials), 200);
        assertThat(first.path("refreshToken").asString()).isNotBlank().isNotEqualTo(second.path("refreshToken").asString());
        assertThat(count("select count(distinct family_id) from refresh_token_session where user_id=?", owner)).isEqualTo(2);
        String a = first.path("accessToken").asString();
        String b = second.path("accessToken").asString();
        assertThat(call(b, get(TASKS + "/inbox"), 200).size()).isZero();

        byte[] png = image("png", 3, 2);
        String key = key();
        JsonNode photo = call(a, upload(key, png, null), 201);
        long taskId = id(photo);
        String path = TASKS + "/" + taskId;
        assertThat(photo.path("title").asString()).isEqualTo("캡처한 이미지");
        assertThat(photo.path("type").asString()).isEqualTo("TODO");
        assertThat(photo.path("status").asString()).isEqualTo("INBOX");
        assertThat(photo.path("hasImage").asBoolean()).isTrue();
        assertThat(photo.path("allDay").asBoolean()).isFalse();
        assertThat(photo.path("notificationEnabled").asBoolean()).isFalse();
        for (String field : List.of("description", "plannedDate", "startAt", "endAt", "notifyAt", "category",
                "linkedGoalId", "recurrence", "targetDate")) {
            assertThat(photo.path(field).isNull()).as(field).isTrue();
        }
        int one = listQueries(b, 1);
        String note = "  내일 2027-01-01\n" + "한".repeat(238) + " ";
        assertThat(note).hasSize(255);
        JsonNode jpeg = call(a, upload(key(), image("jpeg", 3, 2), note), 201);
        assertThat(jpeg.path("description").asString()).isEqualTo(note);
        assertThat(jpeg.path("status").asString()).isEqualTo("INBOX");
        JsonNode link = call(a, json(post(TASKS), Map.of("allDay", false, "title", "link", "description", "https://example.test")), 201);
        assertThat(link.has("hasImage")).isFalse();
        assertThat(link.path("description").asString()).isEqualTo("https://example.test");
        call(a, json(post(TASKS), Map.of("allDay", false, "description", "missing title")), 400);
        assertThat(listQueries(b, 3)).isEqualTo(one);
        checkPixels(b, taskId, "png");
        checkPixels(b, id(jpeg), "jpeg");
        assertThat(call(b, get(TASKS + "/search").param("q", "2027"), 200).toString()).contains("hasImage");
        long dday = id(call(b, json(post("/api/v1/dday-goals"), Map.of("title", "event", "targetDate", DAY)), 201));
        call(b, patch(path + "/dday-goal").param("ddayGoalId", "" + dday), 200);
        assertThat(call(b, get(TASKS + "/inbox"), 200).toString()).contains("event");
        JsonNode moved = call(b, patch(path + "/today").param("date", DAY), 200);
        assertThat(moved.path("ddayGoalTitle").asString()).isEqualTo("event");
        assertThat(moved.path("hasImage").asBoolean()).isTrue();
        assertThat(call(a, get(TASKS + "/today").param("date", DAY), 200).toString()).contains("hasImage");
        assertThat(call(a, get(TASKS + "/inbox"), 200).size()).isEqualTo(2);
        assertThat(call(a, patch(path + "/done").param("completedAt", DAY + "T11:00:00"), 200)
                .path("hasImage").asBoolean()).isTrue();
        assertThat(call(a, get(TASKS + "/done").param("date", DAY), 200).toString()).contains("hasImage");
        mvc.perform(upload(key, png, "  ").header("Authorization", "Bearer " + b))
                .andExpect(status().isCreated()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.data.id").value(taskId)).andExpect(jsonPath("$.data.status").value("DONE"))
                .andExpect(jsonPath("$.data.ddayGoalTitle").value("event"));
        call(a, patch(path + "/done/cancel").param("date", DAY), 200);
        call(a, patch(path + "/inbox"), 200);
        JsonNode updated = call(a, json(put(path), Map.of("allDay", false, "title", "edited", "description", "later")), 200);
        assertThat(updated.path("hasImage").asBoolean()).isTrue();
        assertThat(call(b, get(path), 200).path("description").asString()).isEqualTo("later");
        assertThat(call(b, upload(key, png, null), 201).path("title").asString()).isEqualTo("edited");
        Map<String, String> refresh = Map.of("refreshToken", first.path("refreshToken").asString());
        call(a, json(post(AUTH + "/logout"), refresh), 200);
        call(null, json(post(AUTH + "/refresh"), refresh), 401);
        checkPixels(b, taskId, "png");
        assertRows(owner, 2, 0);
    }

    private int listQueries(String token, int size) throws Exception {
        List<String> statements = new ArrayList<>();
        Sql.statements.set(statements);
        try {
            JsonNode tasks = call(token, get(TASKS + "/inbox"), 200);
            assertThat(tasks.size()).isEqualTo(size);
            assertThat(tasks.toString()).contains("hasImage").doesNotContain("imageBase64", "requestHash", "mediaType");
            assertThat(statements).isNotEmpty().noneMatch(sql -> sql.matches("(?s).*\\btask_image\\b.*")
                    || sql.matches("(?s).*\\bcontent\\b.*"));
            return statements.size();
        } finally {
            Sql.statements.remove();
        }
    }

    private void checkPixels(String token, long taskId, String format) throws Exception {
        JsonNode result = call(token, get(TASKS + "/" + taskId + "/image"), 200);
        assertThat(result.path("taskId").asLong()).isEqualTo(taskId);
        assertThat(result.path("mediaType").asString()).isEqualTo("image/" + format);
        byte[] data = Base64.getDecoder().decode(result.path("imageBase64").asString());
        BufferedImage pixels = ImageIO.read(new ByteArrayInputStream(data));
        assertThat(pixels.getWidth()).isEqualTo(3);
        assertThat(pixels.getHeight()).isEqualTo(2);
        assertThat(pixels.getRGB(1, 1) & 255).isBetween(200, 208);
    }

    @Test
    void ownerCanEditPhotoNoteAtUtf16LimitAndClearIt() throws Exception {
        String owner = token(user());
        String path = TASKS + "/" + id(call(owner, upload(key(), image("png", 1, 1), null), 201));
        String limit = "한".repeat(253) + "😀";
        assertThat(limit).hasSize(255);
        for (String note : Arrays.asList(limit, "", null)) {
            JsonNode edit = mapper.createObjectNode().put("title", "edited").put("description", note).put("allDay", false);
            JsonNode updated = call(owner, json(put(path), edit), 200);
            assertThat(updated.path("description")).isEqualTo(edit.path("description"));
            assertThat(call(owner, get(path), 200).path("description")).isEqualTo(edit.path("description"));
        }
    }

    @Test
    void invalidPhotoEditsCheckOwnershipFirstAndNeverWriteOrExposeTheNote() throws Exception {
        User owner = user();
        String token = token(owner);
        String other = token(user());
        String uploadKey = key();
        byte[] png = image("png", 1, 1);
        String marker = key();
        String original = marker + "x".repeat(255 - marker.length());
        String path = TASKS + "/" + id(call(token, upload(uploadKey, png, original), 201));
        call(token, patch(path + "/today").param("date", DAY), 200);
        JsonNode task = call(token, get(path), 200);
        JsonNode photo = call(token, get(path + "/image"), 200);

        Logger jdbc = (Logger) LoggerFactory.getLogger("org.hibernate.orm.jdbc.error");
        assertThat(jdbc.isWarnEnabled()).isTrue();
        ListAppender<ILoggingEvent> warnings = new ListAppender<>();
        List<String> statements = new ArrayList<>();
        warnings.start();
        jdbc.addAppender(warnings);
        Sql.statements.set(statements);
        try {
            // Keep lone surrogates escaped on the wire so UTF-8 encoding cannot replace them.
            for (String note : List.of(original + "!", original + "!".repeat(45),
                    marker + "한".repeat(254 - marker.length()) + "😀", marker + "\\uD800", marker + "\\uDC00")) {
                String body = """
                        {"title":"changed","description":"%s","category":"changed","allDay":false}
                        """.formatted(note);
                assertEditRejected(put(path).content(body).header("Authorization", "Bearer " + other), marker, 404, 20001);
                assertEditRejected(put(path).content(body).header("Authorization", "Bearer " + token), marker, 400, 10001);
            }
        } finally {
            Sql.statements.remove();
            jdbc.detachAppender(warnings);
            warnings.stop();
        }
        assertThat(warnings.list.isEmpty()).as("no JDBC warnings including SQLState 22001").isTrue();
        assertThat(statements).isNotEmpty().allMatch(sql -> sql.startsWith("select "));
        assertThat(call(token, get(path), 200).equals(task)).as("task and schedule unchanged").isTrue();
        assertThat(call(token, get(path + "/image"), 200).equals(photo)).as("image unchanged").isTrue();
        assertThat(call(token, upload(uploadKey, png, original), 201).equals(task)).as("original receipt replay").isTrue();
        assertRows(owner.getId(), 1, 0);
    }

    private void assertEditRejected(MockHttpServletRequestBuilder request, String marker, int expectedStatus, int code)
            throws Exception {
        String body = mvc.perform(request.contentType("application/json"))
                .andExpect(status().is(expectedStatus))
                .andExpect(header().string("Cache-Control", CACHE))
                .andExpect(jsonPath("$.error.code").value(code))
                .andReturn().getResponse().getContentAsString();
        assertThat(body.contains(marker)).as("no note in error response").isFalse();
    }

    @Test
    void rejectsAnonymousOtherAccountWorkspaceAndInvalidOwnerRelations() throws Exception {
        User owner = user();
        User member = user();
        String a = token(owner);
        String b = token(member);
        byte[] file = image("png", 3, 2);
        long photo = id(call(a, upload(key(), file, "secret"), 201));
        String path = TASKS + "/" + photo;
        call(null, get(path + "/image"), 401);
        call(null, upload(key(), file, null), 401);
        call(b, get(path), 404);
        call(b, delete(path), 404);
        call(b, get(path + "/checklist-items"), 404);
        assertThat(call(b, get(TASKS + "/inbox"), 200).toString()).doesNotContain("secret", "hasImage");
        long workspace = id(call(a, json(post("/api/v1/workspaces"), Map.of("name", "test")), 201));
        String ws = "/api/v1/workspaces/" + workspace;
        long invite = id(call(a, json(post(ws + "/members"), Map.of("email", member.getEmail(), "role", "EDITOR")), 201));
        call(b, json(patch(ws + "/members/" + invite), Map.of("status", "ACTIVE")), 200);
        long shared = id(call(a, json(post(ws + "/tasks"), Map.of("allDay", false, "title", "shared")), 201));
        long plain = id(call(a, json(post(TASKS), Map.of("allDay", false, "title", "ordinary")), 201));
        for (long id : List.of(photo, shared, plain, Long.MAX_VALUE)) {
            assertThat(call(b, get(TASKS + "/" + id + "/image"), 404).path("code").asInt()).isEqualTo(20001);
        }
        call(a, get(TASKS + "/" + shared + "/image"), 404);
        call(a, get(TASKS + "/" + plain + "/image"), 404);
        call(a, get("/api/tasks/" + photo), 403);
        call(b, get(ws + "/tasks/" + photo), 404);
        checkPixels(a, photo, "png");
        db.update("update task set owner_user_id=? where id=?", member.getId(), photo);
        try {
            call(b, get(path + "/image"), 404);
            call(b, get(path), 404);
            call(a, get(path + "/image"), 404);
        } finally {
            db.update("update task set owner_user_id=? where id=?", owner.getId(), photo);
        }
        assertRows(owner.getId(), 1, 0);
    }

    @Test
    void retriesDoNotResurrectDeletedPhotosAndAccountRemovalCleansTombstones() throws Exception {
        User owner = user();
        String a = token(owner);
        String b = token(user());
        byte[] file = image("png", 3, 2);
        String key = key();
        long first = id(call(a, upload(key, file, "note"), 201));
        long another = id(call(a, upload(key(), file, "note"), 201));
        assertThat(first).isNotEqualTo(another);
        assertThat(id(call(b, upload(key, file, "note"), 201))).isNotEqualTo(first);
        assertThat(call(a, upload(key, file, "different"), 409).path("code").asInt()).isEqualTo(10004);
        call(a, upload(key, image("jpeg", 3, 2), "note"), 409);
        assertRows(owner.getId(), 2, 0);
        db.execute("create table image_delete_guard (task_id bigint references task(id))");
        db.update("insert into image_delete_guard values (?)", first);
        call(a, delete(TASKS + "/" + first), 500);
        assertRows(owner.getId(), 2, 0);
        db.update("delete from image_delete_guard where task_id=?", first);
        for (long id : List.of(first, another)) {
            call(a, delete(TASKS + "/" + id), 200);
            call(a, get(TASKS + "/" + id + "/image"), 404);
        }
        call(a, upload(key, file, "note"), 404);
        assertRows(owner.getId(), 0, 2);
        transactions.executeWithoutResult(status -> {
            User locked = users.findWithLockById(owner.getId()).orElseThrow();
            users.delete(locked);
            users.flush();
        });
        assertRows(owner.getId(), 0, 0);
        call(a, get(TASKS + "/" + first + "/image"), 401);
        call(a, upload(key, file, "note"), 401);
    }

    @Test
    void malformedInputsAndUnsupportedFormatsNeverWrite() throws Exception {
        User owner = user();
        String token = token(owner);
        byte[] file = image("png", 1, 1);
        String encoded = Base64.getEncoder().encodeToString(file);
        String prefix = "{\"imageBase64\":\"" + encoded + "\"";
        for (String body : List.of("{}", "[]", "{\"imageBase64\":5}", prefix + ",\"note\":false}",
                prefix + ",\"note\":\"\\ud800\"}", prefix + ",\"note\":null,\"note\":null}",
                prefix + ",\"imageBase64\":\"x\"}", prefix + ",\"workspaceId\":1}", prefix + "}{}",
                "{\"imageBase64\":\"\"}", "{\"imageBase64\":\"AA=\"}", "{\"imageBase64\":\"AB==\"}",
                "{\"imageBase64\":\"data:image/png;base64,AA==\"}")) {
            JsonNode error = call(token, post(UPLOAD).contentType("application/json").content(body)
                    .header("Idempotency-Key", key()), 400);
            assertThat(error.path("code").asInt()).isEqualTo(10001);
        }
        for (MockHttpServletRequestBuilder invalid : List.of(upload("invalid", file, null),
                upload(key(), file, null).header("Idempotency-Key", key()),
                upload(key(), file, null).queryParam("ownerId", "1"),
                upload(key(), file, " ".repeat(256)), upload(key(), file, "한".repeat(254) + "😀"),
                upload(key(), java.util.Arrays.copyOf(file, file.length - 1), null))) {
            call(token, invalid, 400);
        }
        for (MockHttpServletRequestBuilder invalid : List.of(upload(key(), file, null).contentType("text/plain"),
                upload(key(), file, null).contentType("multipart/form-data; boundary=ignored"),
                upload(key(), file, null).header("Content-Encoding", "gzip"),
                upload(key(), new byte[] {1, 2, 3}, null),
                upload(key(), TaskImageInputTest.chunk(file, "acTL", new byte[8]), null))) {
            assertThat(call(token, invalid, 415).path("code").asInt()).isEqualTo(20006);
        }
        assertThat(call(token, upload(key(), image("png", 4097, 1), null), 413).path("code").asInt()).isEqualTo(20005);
        call(token, get(TASKS + "/0/image"), 400);
        call(token, get(TASKS + "/bad/image"), 400);
        assertRows(owner.getId(), 0, 0);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void largeCommittedResponsesAndErrorsNeverLogPayloadOrKey(CapturedOutput output) throws Exception {
        String token = token(user());
        String key = key();
        String marker = "private-" + key();
        BufferedImage image = new BufferedImage(340, 300, BufferedImage.TYPE_INT_RGB);
        java.util.Random random = new java.util.Random(1);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (javax.imageio.stream.MemoryCacheImageOutputStream stream = new javax.imageio.stream.MemoryCacheImageOutputStream(bytes)) {
            ImageIO.write(image, "png", stream);
        }
        long id = id(call(token, upload(key, bytes.toByteArray(), marker), 201));
        JsonNode result = call(token, get("/app" + TASKS + "/" + id + "/image").contextPath("/app"), 200);
        String payload = result.path("imageBase64").asString();
        assertThat(payload.length()).isGreaterThan(65536);
        call(token, get(TASKS + "/search").queryParam("q", marker), 200);
        call(token, upload(key, bytes.toByteArray(), marker.repeat(10)), 400);
        assertThat(output).doesNotContain(token, key, marker, payload.substring(0, 72));
    }
}
