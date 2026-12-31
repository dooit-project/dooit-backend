package pj.dooit.workspace.service;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.ReflectionTestUtils;
import pj.dooit.mail.MailService;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;
import pj.dooit.workspace.domain.*;
import pj.dooit.workspace.dto.*;
import pj.dooit.workspace.exception.*;
import pj.dooit.workspace.repository.*;

import java.util.*;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = "spring.batch.job.enabled=false")
@ActiveProfiles("test")
class WorkspaceNoteServiceTest {
    @Autowired WorkspaceNoteService service;
    @Autowired WorkspaceService workspaceService;
    @Autowired UserRepository users;
    @Autowired SharedWorkspaceRepository spaces;
    @Autowired WorkspaceMemberRepository members;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean WorkspaceNoteRepository notes;
    @MockitoBean MailService mail;
    User owner;
    Long workspaceId;

    @BeforeEach
    void setup() {
        owner = users.save(new User("note-service-" + UUID.randomUUID() + "@example.com", "encoded", "작성자"));
        SharedWorkspace workspace = spaces.save(new SharedWorkspace("노트", null, owner));
        workspaceId = workspace.getId();
        members.save(new WorkspaceMember(workspace, owner, WorkspaceRole.OWNER, WorkspaceMemberStatus.ACTIVE, owner));
    }

    @AfterEach
    void cleanup() {
        reset(notes);
        if (spaces.existsById(workspaceId)) workspaceService.deleteForOwner(workspaceId, owner);
    }

    @Test
    void flushedCreateIncludingNewItemsRollsBack() {
        doAnswer(invocation -> {
            mockingDetails(invocation.getMock()).getMockCreationSettings().getDefaultAnswer().answer(invocation);
            throw new IllegalStateException("test failure after create flush");
        }).when(notes).saveAndFlush(any(WorkspaceNote.class));
        assertThatThrownBy(this::create).isInstanceOf(IllegalStateException.class);
        reset(notes);
        assertThat(service.findAll(workspaceId, owner)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM i join WORKSPACE_NOTE n on n.ID=i.NOTE_ID where n.WORKSPACE_ID=?", Long.class, workspaceId)).isZero();
    }

    @Test
    void flushedReplaceRollsBackRootItemsDeletionAdditionAndOrder() {
        WorkspaceNoteResponse before = create();
        failAfterFlush();
        assertThatThrownBy(() -> service.replace(workspaceId, before.id(), new WorkspaceNoteReplaceRequest(1L, "changed", "changed",
                List.of(new WorkspaceNoteReplaceRequest.Item(before.items().get(1).id(), "changed", true),
                        new WorkspaceNoteReplaceRequest.Item(null, "new", false))), owner)).isInstanceOf(IllegalStateException.class);
        reset(notes);
        assertThat(service.get(workspaceId, before.id(), owner)).isEqualTo(before);
    }

    @Test
    void flushedCheckedAndDeleteRollBack() {
        WorkspaceNoteResponse before = create();
        failAfterFlush();
        assertThatThrownBy(() -> service.setChecked(workspaceId, before.id(), before.items().getFirst().id(),
                new WorkspaceNoteCheckedRequest(1L, true), owner)).isInstanceOf(IllegalStateException.class);
        reset(notes);
        assertThat(service.get(workspaceId, before.id(), owner)).isEqualTo(before);
        failAfterFlush();
        assertThatThrownBy(() -> service.delete(workspaceId, before.id(), 1L, owner)).isInstanceOf(IllegalStateException.class);
        reset(notes);
        assertThat(service.get(workspaceId, before.id(), owner)).isEqualTo(before);
    }

    @Test
    void workspaceCleanupFailureRollsBackNotesAndMembership() {
        WorkspaceNoteResponse before = create();
        failAfterFlush();
        assertThatThrownBy(() -> workspaceService.deleteForOwner(workspaceId, owner)).isInstanceOf(IllegalStateException.class);
        reset(notes);
        assertThat(spaces.existsById(workspaceId)).isTrue();
        assertThat(members.findByWorkspaceIdAndUserId(workspaceId, owner.getId())).isPresent();
        assertThat(service.get(workspaceId, before.id(), owner)).isEqualTo(before);
    }

    @Test
    void directDatabaseNoteDeleteCascadesItems() {
        WorkspaceNoteResponse note = create();
        jdbc.update("delete from WORKSPACE_NOTE where ID=?", note.id());
        assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM where NOTE_ID=?", Long.class, note.id())).isZero();
    }

    @Test
    void aggregatePrevalidationAndOverflowCannotPartiallyMutate() {
        WorkspaceNote note = new WorkspaceNote(spaces.findById(workspaceId).orElseThrow(), "title", "body", List.of("a", "b"));
        ReflectionTestUtils.setField(note.getItems().get(0), "id", 10L);
        ReflectionTestUtils.setField(note.getItems().get(1), "id", 11L);
        assertThatThrownBy(() -> note.replace("changed", "changed", List.of(new WorkspaceNote.ReplacementItem(10L, "changed", true),
                new WorkspaceNote.ReplacementItem(99L, "foreign", false)))).isInstanceOf(WorkspaceNoteItemNotFoundException.class);
        assertThat(note.getTitle()).isEqualTo("title");
        assertThat(note.getVersion()).isEqualTo(1);
        assertThat(note.getItems().getFirst().getTitle()).isEqualTo("a");
        ReflectionTestUtils.setField(note, "version", Long.MAX_VALUE);
        assertThatThrownBy(() -> note.setChecked(10L, true)).isInstanceOf(WorkspaceNoteConflictException.class);
        assertThat(note.getItems().getFirst().isChecked()).isFalse();
        assertThatThrownBy(() -> note.replace("changed", null, List.of())).isInstanceOf(WorkspaceNoteConflictException.class);
        assertThat(note.getBody()).isEqualTo("body");
        assertThat(note.getItems()).hasSize(2);
    }

    @Test
    void serviceAlsoRejectsRawLimitsAndInvalidItemsWithoutHttpValidation() {
        assertThatThrownBy(() -> service.create(workspaceId, new WorkspaceNoteCreateRequest(" ".repeat(100) + "x", null, null), owner)).isInstanceOf(WorkspaceValidationException.class);
        assertThatThrownBy(() -> service.create(workspaceId, new WorkspaceNoteCreateRequest("x", " ".repeat(4001), null), owner)).isInstanceOf(WorkspaceValidationException.class);
        assertThatThrownBy(() -> service.create(workspaceId, new WorkspaceNoteCreateRequest("x", null, List.of(new WorkspaceNoteCreateRequest.Item(" ".repeat(120) + "x"))), owner)).isInstanceOf(WorkspaceValidationException.class);
        WorkspaceNoteResponse note = create();
        assertThatThrownBy(() -> service.replace(workspaceId, note.id(), new WorkspaceNoteReplaceRequest(1L, "changed", null, null), owner)).isInstanceOf(WorkspaceValidationException.class);
        assertThatThrownBy(() -> service.replace(workspaceId, note.id(), new WorkspaceNoteReplaceRequest(1L, "changed", null,
                List.of(new WorkspaceNoteReplaceRequest.Item(null, "x", null))), owner)).isInstanceOf(WorkspaceValidationException.class);
        assertThat(service.get(workspaceId, note.id(), owner)).isEqualTo(note);
    }

    private WorkspaceNoteResponse create() {
        return service.create(workspaceId, new WorkspaceNoteCreateRequest("이번 주 장보기", "장을 볼 때 같이 확인해요.",
                List.of(new WorkspaceNoteCreateRequest.Item("우유"), new WorkspaceNoteCreateRequest.Item("계란"), new WorkspaceNoteCreateRequest.Item("두부"))), owner);
    }
    private void failAfterFlush() {
        doAnswer(invocation -> {
            mockingDetails(invocation.getMock()).getMockCreationSettings().getDefaultAnswer().answer(invocation);
            throw new IllegalStateException("test failure after real flush");
        }).when(notes).flush();
    }
}
