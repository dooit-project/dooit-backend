package pj.dooit.workspace.controller;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import pj.dooit.auth.service.JwtTokenService;
import pj.dooit.mail.MailService;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;
import pj.dooit.workspace.domain.*;
import pj.dooit.workspace.dto.*;
import pj.dooit.workspace.repository.*;
import pj.dooit.workspace.service.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = "spring.batch.job.enabled=false")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class WorkspaceNoteV1IntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired UserRepository users;
    @Autowired JwtTokenService tokens;
    @Autowired SharedWorkspaceRepository workspaces;
    @Autowired WorkspaceMemberRepository members;
    @Autowired WorkspaceService workspaceService;
    @Autowired WorkspaceNoteService service;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean WorkspaceNoteRepository notes;
    @MockitoBean MailService mail;

    User owner;
    Long workspaceId;
    String ownerToken;
    List<Long> cleanup;

    @BeforeEach
    void fixture() {
        cleanup = new ArrayList<>();
        owner = user("owner");
        ownerToken = tokens.createAccessToken(owner).tokenValue();
        workspaceId = space("우리 집", owner);
    }

    @AfterEach
    void cleanup() {
        reset(notes);
        for (Long id : cleanup) {
            if (workspaces.existsById(id)) {
                jdbc.update("delete from WORKSPACE_MEMBER where WORKSPACE_ID = ?", id);
                jdbc.update("delete from SHARED_WORKSPACE where ID = ?", id);
            }
        }
    }

    @Test
    void titleOnlyAndChecklistCrudPreserveIdentityOrderTimestampsAndGetHasNoSideEffects() throws Exception {
        long taskCount = count("TASK"), occurrenceCount = count("GOAL_PLAN_OCCURRENCE");
        JsonNode memo = create("{\"title\":\" 함께 정한 약속 \",\"role\":\"OWNER\",\"date\":\"2026-12-13\"}");
        assertThat(memo.get("title").asText()).isEqualTo("함께 정한 약속");
        assertThat(memo.get("body").isNull()).isTrue();
        assertThat(memo.get("items").size()).isZero();
        assertThat(memo.get("version").asLong()).isEqualTo(1);
        assertThat(memo.get("createdAt")).isEqualTo(memo.get("updatedAt"));

        JsonNode original = grocery();
        long id = original.get("id").asLong();
        long milk = itemId(original, 0), egg = itemId(original, 1);
        assertThat(original.get("items").get(0).get("checked").asBoolean()).isFalse();
        JsonNode checked = data(call(patch(path(id) + "/items/" + milk + "/checked"), ownerToken,
                "{\"expectedVersion\":1,\"checked\":true,\"title\":\"ignored\"}", 200));
        assertThat(checked.get("version").asLong()).isEqualTo(2);
        assertThat(checked.get("title")).isEqualTo(original.get("title"));
        assertThat(checked.get("body")).isEqualTo(original.get("body"));
        assertThat(checked.get("items").get(1)).isEqualTo(original.get("items").get(1));
        assertThat(checked.get("createdAt")).isEqualTo(original.get("createdAt"));

        JsonNode replaced = data(call(put(path(id)), ownerToken, json(Map.of("expectedVersion", 2,
                "title", "이번 주 장보기", "body", "장보기 전에 확인", "items", List.of(
                Map.of("id", egg, "title", " 계란 ", "checked", false),
                Map.of("id", milk, "title", "우유", "checked", true),
                Map.of("title", "사과", "checked", false)))), 200));
        assertThat(replaced.get("version").asLong()).isEqualTo(3);
        assertThat(itemId(replaced, 0)).isEqualTo(egg);
        assertThat(itemId(replaced, 1)).isEqualTo(milk);
        assertThat(itemId(replaced, 2)).isNotEqualTo(itemId(original, 2));
        for (int i = 0; i < 3; i++) assertThat(replaced.get("items").get(i).get("sortOrder").asInt()).isEqualTo(i);
        assertThat(replaced.get("items").get(0).get("createdAt")).isEqualTo(original.get("items").get(1).get("createdAt"));
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM where ID = ?", Long.class, itemId(original, 2))).isZero();
        String same = json(Map.of("expectedVersion", 3, "title", "이번 주 장보기", "body", "장보기 전에 확인", "items", replaceItems(replaced)));
        assertThat(data(call(put(path(id)), ownerToken, same, 200))).isEqualTo(replaced);
        assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(replaced);
        assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(replaced);
        JsonNode list = data(call(get(base()), ownerToken, null, 200));
        assertThat(list.get(0)).isEqualTo(memo);
        assertThat(list.get(1)).isEqualTo(replaced);

        JsonNode cleared = data(call(put(path(id)), ownerToken,
                "{\"expectedVersion\":3,\"title\":\"함께 정한 약속\",\"items\":[]}", 200));
        assertThat(cleared.get("version").asLong()).isEqualTo(4);
        assertThat(cleared.get("body").isNull()).isTrue();
        assertThat(cleared.get("items").size()).isZero();
        call(delete(path(id)).param("expectedVersion", "4"), ownerToken, null, 200);
        call(get(path(id)), ownerToken, null, 404, 50003);
        assertThat(count("TASK")).isEqualTo(taskCount);
        assertThat(count("GOAL_PLAN_OCCURRENCE")).isEqualTo(occurrenceCount);
    }

    @Test
    void allSixRoutesUseCurrentMembershipAndAuthentication() throws Exception {
        List<String> actors = new ArrayList<>();
        actors.add(ownerToken);
        for (WorkspaceRole role : List.of(WorkspaceRole.EDITOR, WorkspaceRole.VIEWER)) {
            User actor = user(role.name());
            addMember(actor, role, WorkspaceMemberStatus.ACTIVE);
            actors.add(tokens.createAccessToken(actor).tokenValue());
        }
        for (WorkspaceMemberStatus status : List.of(WorkspaceMemberStatus.PENDING, WorkspaceMemberStatus.REMOVED)) {
            User actor = user(status.name());
            addMember(actor, WorkspaceRole.EDITOR, status);
            actors.add(tokens.createAccessToken(actor).tokenValue());
        }
        actors.add(tokens.createAccessToken(user("outsider")).tokenValue());
        actors.add(null);
        actors.add(tokens.createGuestAccessToken(users.save(User.guest(LocalDateTime.now().plusDays(31)))).tokenValue());
        for (int actor = 0; actor < actors.size(); actor++) {
            for (int route = 0; route < 6; route++) {
                JsonNode note = grocery();
                long id = note.get("id").asLong();
                MockHttpServletRequestBuilder request = switch (route) {
                    case 0 -> post(base());
                    case 1 -> get(base());
                    case 2 -> get(path(id));
                    case 3 -> put(path(id));
                    case 4 -> patch(path(id) + "/items/" + itemId(note, 0) + "/checked");
                    default -> delete(path(id)).param("expectedVersion", "1");
                };
                String body = switch (route) {
                    case 0 -> "{\"title\":\"새 메모\",\"role\":\"OWNER\"}";
                    case 3 -> "{\"expectedVersion\":1,\"title\":\"수정\",\"items\":[]}";
                    case 4 -> "{\"expectedVersion\":1,\"checked\":true}";
                    default -> null;
                };
                int expected = actor < 2 || actor == 2 && (route == 1 || route == 2) ? (route == 0 ? 201 : 200)
                        : actor == 2 || actor == 7 ? 403 : actor == 6 ? 401 : 404;
                clearInvocations(notes);
                call(request, actors.get(actor), body, expected, expected == 401 ? 11002 : expected == 403 ? 11003 : expected == 404 ? 50001 : 0);
                if (expected >= 400) {
                    verifyNoInteractions(notes);
                    assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(note);
                }
            }
        }
    }

    @Test
    void crossSpaceAndCrossNoteIdsAreScopedAndVersionHasPriority() throws Exception {
        JsonNode note = grocery(), otherNote = grocery();
        long id = note.get("id").asLong(), foreignItem = itemId(otherNote, 0);
        long second = space("다른 공간", owner);
        WorkspaceNoteResponse foreign = service.create(second,
                new WorkspaceNoteCreateRequest("다른 공간 노트", null, List.of(new WorkspaceNoteCreateRequest.Item("외부 항목"))), owner);
        for (long foreignNoteId : List.of(foreign.id(), Long.MAX_VALUE)) {
            call(get(path(foreignNoteId)), ownerToken, null, 404, 50003);
            call(put(path(foreignNoteId)), ownerToken, "{\"expectedVersion\":1,\"title\":\"x\",\"items\":[]}", 404, 50003);
            call(delete(path(foreignNoteId)).param("expectedVersion", "1"), ownerToken, null, 404, 50003);
            call(patch(path(foreignNoteId) + "/items/1/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":true}", 404, 50003);
        }
        for (long bad : List.of(foreignItem, foreign.items().getFirst().id(), Long.MAX_VALUE)) {
            call(patch(path(id) + "/items/" + bad + "/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":true}", 404, 50004);
            call(put(path(id)), ownerToken, json(Map.of("expectedVersion", 1, "title", "must rollback", "body", "changed",
                    "items", List.of(Map.of("id", itemId(note, 0), "title", "changed", "checked", true),
                            Map.of("id", bad, "title", "foreign", "checked", false)))), 404, 50004);
            call(patch(path(id) + "/items/" + bad + "/checked"), ownerToken, "{\"expectedVersion\":2,\"checked\":false}", 409, 50005);
        }
        assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(note);
        Long empty = space("빈 공간", owner);
        assertThat(data(call(get("/api/v1/workspaces/" + empty + "/notes"), ownerToken, null, 200)).size()).isZero();
        call(get("/api/v1/workspaces/" + Long.MAX_VALUE + "/notes"), ownerToken, null, 404, 50001);
    }

    @Test
    void staleWritesInBothDirectionsAndSameValueNeverOverwriteCurrentData() throws Exception {
        JsonNode initial = grocery();
        long id = initial.get("id").asLong(), milk = itemId(initial, 0), egg = itemId(initial, 1);
        JsonNode v2 = data(call(patch(path(id) + "/items/" + milk + "/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":true}", 200));
        JsonNode v3 = data(call(put(path(id)), ownerToken, json(Map.of("expectedVersion", 2, "title", "이번 주 장보기", "body", "장보기 전에 확인", "items", replaceItems(v2))), 200));
        call(patch(path(id) + "/items/" + egg + "/checked"), ownerToken, "{\"expectedVersion\":2,\"checked\":true}", 409, 50005);
        call(patch(path(id) + "/items/" + milk + "/checked"), ownerToken, "{\"expectedVersion\":2,\"checked\":true}", 409, 50005);
        call(put(path(id)), ownerToken, "{\"expectedVersion\":2,\"title\":\"stale\",\"items\":[]}", 409, 50005);
        call(delete(path(id)).param("expectedVersion", "2"), ownerToken, null, 409, 50005);
        assertThat(data(call(patch(path(id) + "/items/" + milk + "/checked"), ownerToken, "{\"expectedVersion\":3,\"checked\":true}", 200))).isEqualTo(v3);
        assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(v3);

        JsonNode second = grocery(); long secondId = second.get("id").asLong();
        call(patch(path(secondId) + "/items/" + itemId(second, 0) + "/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":true}", 200);
        JsonNode checked = data(call(patch(path(secondId) + "/items/" + itemId(second, 1) + "/checked"), ownerToken, "{\"expectedVersion\":2,\"checked\":true}", 200));
        call(put(path(secondId)), ownerToken, json(Map.of("expectedVersion", 2, "title", "stale", "items", replaceItems(second))), 409, 50005);
        assertThat(data(call(get(path(secondId)), ownerToken, null, 200))).isEqualTo(checked);
        call(delete(path(secondId)).param("expectedVersion", "3"), ownerToken, null, 200);
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM where NOTE_ID = ?", Long.class, secondId)).isZero();
        call(delete(path(secondId)).param("expectedVersion", "3"), ownerToken, null, 404, 50003);
    }

    @Test
    void actualSpringBindingRejectsCoercionAndMalformedTokensLocally() throws Exception {
        JsonNode note = grocery(); long id = note.get("id").asLong(), item = itemId(note, 0);
        for (String title : List.of("23", "true", "{}", "[]", "null", "\"\"", "\"   \"")) {
            call(post(base()), ownerToken, "{\"title\":" + title + "}", 400, 10001);
        }
        for (String version : List.of("2.9", "\"1\"", "true", "{}", "[]", "null", "0", "-1", "9223372036854775808")) {
            call(patch(path(id) + "/items/" + item + "/checked"), ownerToken, "{\"expectedVersion\":" + version + ",\"checked\":true}", 400, 10001);
            call(put(path(id)), ownerToken, "{\"expectedVersion\":" + version + ",\"title\":\"x\",\"items\":[]}", 400, 10001);
        }
        for (String checked : List.of("1", "0", "\"true\"", "\"false\"", "{}", "[]", "null")) {
            call(patch(path(id) + "/items/" + item + "/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":" + checked + "}", 400, 10001);
        }
        for (String bad : List.of("{}", "[]", "null", "{", "{\"title\":\"x\",\"body\":23}", "{\"title\":\"x\",\"items\":[null]}", "{\"title\":\"x\",\"items\":{}}", "{\"title\":\"x\",\"items\":[{\"title\":23}]}")) {
            call(post(base()), ownerToken, bad, 400, 10001);
        }
        for (String bad : List.of("{\"expectedVersion\":1,\"title\":\"x\"}", "{\"expectedVersion\":1,\"title\":\"x\",\"items\":null}",
                "{\"title\":\"x\",\"items\":[]}", "{\"expectedVersion\":1,\"items\":[]}",
                "{\"expectedVersion\":1,\"title\":\"x\",\"items\":[{\"title\":\"x\"}]}")) {
            call(put(path(id)), ownerToken, bad, 400, 10001);
        }
        for (String bad : List.of("{}", "{\"expectedVersion\":1}", "{\"checked\":true}")) {
            call(patch(path(id) + "/items/" + item + "/checked"), ownerToken, bad, 400, 10001);
        }
        for (String version : List.of("0", "-1", "1.0", "1e0", "9223372036854775808", "true", " 1 ")) {
            call(delete(path(id)).param("expectedVersion", version), ownerToken, null, 400, 10001);
        }
        call(delete(path(id)), ownerToken, "{\"expectedVersion\":1}", 400, 10001);
        assertThat(data(call(get(path(id)), ownerToken, null, 200))).isEqualTo(note);
    }

    @Test
    void rawUtf16LimitsAndBodyNullAndItemIdentityValidation() throws Exception {
        create(json(Map.of("title", "가".repeat(100), "body", "가".repeat(4000), "items", List.of(Map.of("title", "가".repeat(120))))));
        create(json(Map.of("title", "😀".repeat(50))));
        for (Map<String, Object> bad : List.<Map<String, Object>>of(Map.of("title", "가".repeat(101)),
                Map.of("title", " ".repeat(100) + "x"), Map.of("title", "😀".repeat(51)),
                Map.of("title", "x", "body", " ".repeat(4001)), Map.of("title", "x", "items", List.of(Map.of("title", "가".repeat(121)))))) {
            call(post(base()), ownerToken, json(bad), 400, 10001);
        }
        List<Map<String, String>> hundred = java.util.stream.IntStream.range(0, 100).mapToObj(i -> Map.of("title", "항목" + i)).toList();
        assertThat(create(json(Map.of("title", "100항목", "items", hundred))).get("items").size()).isEqualTo(100);
        List<Map<String, String>> tooMany = new ArrayList<>(hundred); tooMany.add(Map.of("title", "101"));
        call(post(base()), ownerToken, json(Map.of("title", "x", "items", tooMany)), 400, 10001);
        assertThat(create("{\"title\":\"x\",\"body\":\" \\n\\t\",\"items\":null}").get("body").isNull()).isTrue();
        JsonNode note = create("{\"title\":\"x\",\"body\":\"  줄1\\n줄2  \",\"items\":[{\"title\":\"a\",\"children\":[{\"title\":\"ignored\"}]}]}");
        assertThat(note.get("body").asText()).isEqualTo("  줄1\n줄2  ");
        long id = note.get("id").asLong();
        Map<String, Object> same = Map.of("id", itemId(note, 0), "title", "a", "checked", false);
        call(put(path(id)), ownerToken, json(Map.of("expectedVersion", 1, "title", "x", "items", List.of(same, same))), 400, 10001);
        for (String itemId : List.of("\"1\"", "1.2", "true", "0", "-1", "9223372036854775808")) {
            call(put(path(id)), ownerToken, "{\"expectedVersion\":1,\"title\":\"x\",\"items\":[{\"id\":" + itemId + ",\"title\":\"x\",\"checked\":false}]}", 400, 10001);
        }
        JsonNode clear = data(call(put(path(id)), ownerToken, "{\"expectedVersion\":1,\"title\":\"x\",\"body\":null,\"items\":[{\"id\":null,\"title\":\"b\",\"checked\":false}]}", 200));
        assertThat(clear.get("body").isNull()).isTrue();
        assertThat(itemId(clear, 0)).isNotEqualTo(itemId(note, 0));
    }

    @Test
    void committedRevocationPrecedesStaleVersionAndWorkspaceDeletionCleansOnlyItsChildren() throws Exception {
        User editor = user("editor"); WorkspaceMember member = addMember(editor, WorkspaceRole.EDITOR, WorkspaceMemberStatus.ACTIVE);
        String token = tokens.createAccessToken(editor).tokenValue();
        JsonNode note = grocery(); long id = note.get("id").asLong();
        workspaceService.updateMember(workspaceId, member.getId(), new WorkspaceMemberUpdateRequest(WorkspaceRole.VIEWER, null), owner);
        call(patch(path(id) + "/items/" + itemId(note, 0) + "/checked"), token, "{\"expectedVersion\":99,\"checked\":true}", 403, 11003);
        workspaceService.removeMember(workspaceId, member.getId(), owner);
        call(put(path(id)), token, "{\"expectedVersion\":99,\"title\":\"stale\",\"items\":[]}", 404, 50001);
        Long other = space("별도 공간", owner);
        WorkspaceNoteResponse kept = service.create(other, new WorkspaceNoteCreateRequest("보존", null, List.of(new WorkspaceNoteCreateRequest.Item("항목"))), owner);
        workspaceService.deleteForOwner(workspaceId, owner);
        call(get(path(id)), ownerToken, null, 404, 50001);
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE where WORKSPACE_ID = ?", Long.class, workspaceId)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM where NOTE_ID = ?", Long.class, id)).isZero();
        assertThat(service.get(other, kept.id(), owner)).isEqualTo(kept);
    }

    @Test
    void submittedJwtWorkspaceRoleDoesNotOverrideServerViewerMembership() throws Exception {
        User viewer = user("viewer");
        addMember(viewer, WorkspaceRole.VIEWER, WorkspaceMemberStatus.ACTIVE);
        JsonNode note = grocery();
        MvcResult result = mvc.perform(put(path(note.get("id").asLong()))
                .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt()
                        .jwt(jwt -> jwt.subject(viewer.getId().toString()).claim("role", "OWNER").claim("accountType", "REGISTERED")))
                .contentType(MediaType.APPLICATION_JSON).content("{\"expectedVersion\":1,\"title\":\"forbidden\",\"items\":[]}")).andReturn();
        assertThat(result.getResponse().getStatus()).isEqualTo(403);
        assertThat(mapper.readTree(result.getResponse().getContentAsString()).get("error").get("code").asInt()).isEqualTo(11003);
        assertThat(data(call(get(path(note.get("id").asLong())), ownerToken, null, 200))).isEqualTo(note);
    }

    @Test
    void lockFailureIsLocalConflictAndRollsBackMutation() throws Exception {
        JsonNode note = grocery();
        doThrow(new org.springframework.dao.CannotAcquireLockException("test lock failure")).when(notes).flush();
        call(patch(path(note.get("id").asLong()) + "/items/" + itemId(note, 0) + "/checked"), ownerToken,
                "{\"expectedVersion\":1,\"checked\":true}", 409, 50005);
        reset(notes);
        assertThat(data(call(get(path(note.get("id").asLong())), ownerToken, null, 200))).isEqualTo(note);
    }

    @Test
    void noteChangesAndWorkspaceDeletionPreservePersonalTaskChecklistAndOtherWorkspace() throws Exception {
        MvcResult taskResult = mvc.perform(post("/api/v1/tasks").header("Authorization", "Bearer " + ownerToken)
                .contentType(MediaType.APPLICATION_JSON).content(json(new pj.dooit.task.dto.TaskRequest("개인 할 일", null, null, null, null, false))))
                .andReturn();
        assertThat(taskResult.getResponse().getStatus()).as(taskResult.getResponse().getContentAsString()).isEqualTo(201);
        long taskId = mapper.readTree(taskResult.getResponse().getContentAsString()).get("data").get("id").asLong();
        MvcResult checklist = mvc.perform(post("/api/v1/tasks/" + taskId + "/checklist-items")
                .header("Authorization", "Bearer " + ownerToken).contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"개인 항목\"}")).andReturn();
        assertThat(checklist.getResponse().getStatus()).isEqualTo(201);
        JsonNode checklistBefore = mapper.readTree(mvc.perform(get("/api/v1/tasks/" + taskId + "/checklist-items")
                .header("Authorization", "Bearer " + ownerToken)).andReturn().getResponse().getContentAsString()).get("data");
        User other = user("other-owner");
        long otherSpace = space("다른 사용자의 공간", other);
        WorkspaceNoteResponse kept = service.create(otherSpace, new WorkspaceNoteCreateRequest("보존", "본문", null), other);
        JsonNode note = grocery(); long id = note.get("id").asLong();
        call(patch(path(id) + "/items/" + itemId(note, 0) + "/checked"), ownerToken, "{\"expectedVersion\":1,\"checked\":true}", 200);
        workspaceService.deleteForOwner(workspaceId, owner);
        assertThat(service.get(otherSpace, kept.id(), other)).isEqualTo(kept);
        JsonNode checklistAfter = mapper.readTree(mvc.perform(get("/api/v1/tasks/" + taskId + "/checklist-items")
                .header("Authorization", "Bearer " + ownerToken)).andReturn().getResponse().getContentAsString()).get("data");
        assertThat(checklistAfter).isEqualTo(checklistBefore);
        assertThat(jdbc.queryForObject("select count(*) from TASK where ID=?", Long.class, taskId)).isEqualTo(1);
        mvc.perform(delete("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + ownerToken));
    }

    private JsonNode grocery() throws Exception {
        return create("{\"title\":\"이번 주 장보기\",\"body\":\"장을 볼 때 같이 확인해요.\",\"items\":[{\"title\":\"우유\"},{\"title\":\"계란\"},{\"title\":\"두부\"}]}");
    }
    private JsonNode create(String body) throws Exception { return data(call(post(base()), ownerToken, body, 201)); }
    private String base() { return "/api/v1/workspaces/" + workspaceId + "/notes"; }
    private String path(long id) { return base() + "/" + id; }
    private String json(Object value) { return mapper.writeValueAsString(value); }
    private JsonNode data(MvcResult result) throws Exception { return mapper.readTree(result.getResponse().getContentAsString()).get("data"); }
    private long itemId(JsonNode note, int index) { return note.get("items").get(index).get("id").asLong(); }
    private long count(String table) { return jdbc.queryForObject("select count(*) from " + table, Long.class); }
    private List<Map<String, Object>> replaceItems(JsonNode note) {
        List<Map<String, Object>> items = new ArrayList<>();
        note.get("items").forEach(item -> items.add(Map.of("id", item.get("id").asLong(), "title", item.get("title").asText(), "checked", item.get("checked").asBoolean())));
        return items;
    }
    private User user(String name) { return users.save(new User("shared-note-" + name + "-" + UUID.randomUUID() + "@example.com", "encoded", "노트 사용자")); }
    private Long space(String name, User user) {
        SharedWorkspace space = workspaces.save(new SharedWorkspace(name, null, user));
        members.save(new WorkspaceMember(space, user, WorkspaceRole.OWNER, WorkspaceMemberStatus.ACTIVE, user));
        cleanup.add(space.getId()); return space.getId();
    }
    private WorkspaceMember addMember(User user, WorkspaceRole role, WorkspaceMemberStatus status) {
        return members.save(new WorkspaceMember(workspaces.findById(workspaceId).orElseThrow(), user, role, status, owner));
    }
    private MvcResult call(MockHttpServletRequestBuilder request, String token, String body, int status, int... code) throws Exception {
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        MvcResult result = mvc.perform(request).andReturn();
        assertThat(result.getResponse().getStatus()).as(result.getResponse().getContentAsString()).isEqualTo(status);
        assertThat(result.getResponse().getHeader("Cache-Control")).contains("no-store");
        if (code.length > 0 && code[0] != 0) {
            JsonNode response = mapper.readTree(result.getResponse().getContentAsString());
            assertThat(response.get("error").get("code").asInt()).isEqualTo(code[0]);
            assertThat(response.get("status").asText()).isEqualTo("fail");
            assertThat(response.get("data").isNull()).isTrue();
        }
        return result;
    }
}
