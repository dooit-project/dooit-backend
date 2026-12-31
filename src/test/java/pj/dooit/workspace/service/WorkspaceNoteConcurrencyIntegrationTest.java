package pj.dooit.workspace.service;

import jakarta.persistence.EntityManager;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.*;
import pj.dooit.auth.service.JwtTokenService;
import pj.dooit.mail.MailService;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;
import pj.dooit.workspace.domain.*;
import pj.dooit.workspace.dto.*;
import pj.dooit.workspace.exception.*;
import pj.dooit.workspace.repository.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

@SpringBootTest(properties = {"spring.batch.job.enabled=false",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector=pj.dooit.workspace.service.WorkspaceNoteConcurrencyIntegrationTest$SqlTrace"})
@AutoConfigureMockMvc
@ActiveProfiles("test")
public class WorkspaceNoteConcurrencyIntegrationTest {
    @Autowired WorkspaceNoteService service;
    @Autowired WorkspaceService workspaceService;
    @MockitoSpyBean WorkspaceMemberRepository members;
    @Autowired UserRepository users;
    @Autowired PlatformTransactionManager transactions;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired JwtTokenService tokens;
    @MockitoSpyBean WorkspaceNoteRepository notes;
    @MockitoSpyBean SharedWorkspaceRepository spaces;
    @MockitoBean MailService mail;
    User owner, editor;
    Long workspaceId, memberId;
    WorkspaceNoteResponse note;

    @BeforeEach
    void fixture() {
        owner = users.save(new User("note-lock-owner-" + UUID.randomUUID() + "@example.com", "encoded", "owner"));
        editor = users.save(new User("note-lock-editor-" + UUID.randomUUID() + "@example.com", "encoded", "editor"));
        SharedWorkspace workspace = spaces.save(new SharedWorkspace("잠금", null, owner));
        workspaceId = workspace.getId();
        members.save(new WorkspaceMember(workspace, owner, WorkspaceRole.OWNER, WorkspaceMemberStatus.ACTIVE, owner));
        memberId = members.save(new WorkspaceMember(workspace, editor, WorkspaceRole.EDITOR, WorkspaceMemberStatus.ACTIVE, owner)).getId();
        note = service.create(workspaceId, new WorkspaceNoteCreateRequest("title", "body", List.of(new WorkspaceNoteCreateRequest.Item("item"))), owner);
    }

    @AfterEach
    void cleanup() {
        SqlTrace.events.remove();
        reset(notes, spaces, members);
        if (spaces.existsById(workspaceId)) workspaceService.deleteForOwner(workspaceId, owner);
    }

    @Test
    void actualHttpWritesHaveSeparateUserTransactionAndFirstNoteSelectAfterBothLocks() throws Exception {
        String base = "/api/v1/workspaces/" + workspaceId + "/notes";
        for (int operation = 0; operation < 4; operation++) {
            SqlTrace.events.set(new ArrayList<>());
            var request = switch (operation) {
                case 0 -> post(base).content("{\"title\":\"created\"}");
                case 1 -> put(base + "/" + note.id()).content("{\"expectedVersion\":1,\"title\":\"changed\",\"items\":[{\"id\":" + note.items().getFirst().id() + ",\"title\":\"item\",\"checked\":false}]}");
                case 2 -> patch(base + "/" + note.id() + "/items/" + note.items().getFirst().id() + "/checked").content("{\"expectedVersion\":2,\"checked\":true}");
                default -> delete(base + "/" + note.id()).param("expectedVersion", "3");
            };
            int status = mvc.perform(request.contentType(MediaType.APPLICATION_JSON).header("Authorization", "Bearer " + tokens.createAccessToken(owner).tokenValue())).andReturn().getResponse().getStatus();
            assertThat(status).isEqualTo(operation == 0 ? 201 : 200);
            List<SqlEvent> events = SqlTrace.events.get();
            assertThat(events).anySatisfy(event -> {
                assertThat(event.transaction()).contains("CurrentUserService.requireUser");
                assertThat(event.readOnly()).isTrue();
            });
            List<SqlEvent> writing = events.stream().filter(event -> event.transaction() != null && event.transaction().contains("WorkspaceNoteService.")).toList();
            assertLockedBeforeOrdinaryRead(writing);
            System.out.println("NOTE_WRITE_SQL " + operation + " " + writing);
            if (operation != 0) {
                SqlEvent firstRead = writing.stream().filter(event -> event.sql().startsWith("select") && !event.sql().contains("for update")).findFirst().orElseThrow();
                assertThat(firstRead.sql()).contains("workspace_note", "workspace_note_item");
            }
        }
    }

    @Test
    void readsFetchRootAndItemsInOneReadOnlySelectAndNeverWrite() throws Exception {
        String base = "/api/v1/workspaces/" + workspaceId + "/notes";
        for (String path : List.of(base, base + "/" + note.id())) {
            SqlTrace.events.set(new ArrayList<>());
            assertThat(mvc.perform(get(path).header("Authorization", "Bearer " + tokens.createAccessToken(owner).tokenValue()))
                    .andReturn().getResponse().getStatus()).isEqualTo(200);
            List<SqlEvent> noteReads = SqlTrace.events.get().stream()
                    .filter(event -> event.sql().contains("from \"workspace_note\"")).toList();
            assertThat(noteReads).hasSize(1);
            assertThat(noteReads.getFirst().sql()).contains("left join", "workspace_note_item");
            assertThat(noteReads.getFirst().readOnly()).isTrue();
            assertThat(SqlTrace.events.get()).allSatisfy(event -> assertThat(event.sql())
                    .doesNotStartWith("insert").doesNotStartWith("update").doesNotStartWith("delete"));
        }
        assertThat(service.get(workspaceId, note.id(), owner)).isEqualTo(note);
    }

    @Test
    void managedMembershipRefreshObservesSeparatelyCommittedDowngrade() throws Exception {
        CountDownLatch loaded = new CountDownLatch(1), changed = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> stale = executor.submit(() -> {
                TransactionTemplate tx = new TransactionTemplate(transactions);
                tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
                assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                    WorkspaceMember managed = members.findById(memberId).orElseThrow();
                    assertThat(managed.getRole()).isEqualTo(WorkspaceRole.EDITOR);
                    loaded.countDown(); await(changed);
                    assertThat(managed.getRole()).isEqualTo(WorkspaceRole.EDITOR);
                    workspaceService.requireEditableWorkspaceForUpdate(workspaceId, editor);
                })).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            });
            await(loaded);
            new TransactionTemplate(transactions).executeWithoutResult(status -> jdbc.update("update WORKSPACE_MEMBER set ROLE='VIEWER' where ID=?", memberId));
            changed.countDown(); stale.get(10, TimeUnit.SECONDS);
        } finally { changed.countDown(); }
        assertThat(service.get(workspaceId, note.id(), owner)).isEqualTo(note);
    }

    @Test
    void sameFetchedVersionWritersWaitForCommitThenSecondConflicts() throws Exception {
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1), attempting = new CountDownLatch(1), committed = new CountDownLatch(1);
        pauseFirstRead(locked, release, committed);
        observeSecondLock(attempting);
        try (ExecutorService first = executor("note-first"); ExecutorService second = executor("note-second")) {
            Future<WorkspaceNoteResponse> winner = first.submit(() -> check(owner, 1L));
            await(locked);
            Future<?> stale = second.submit(() -> assertThatThrownBy(() -> service.replace(workspaceId, note.id(),
                    new WorkspaceNoteReplaceRequest(1L, "stale", "stale", List.of()), editor)).isInstanceOf(WorkspaceNoteConflictException.class));
            await(attempting);
            assertThatThrownBy(() -> stale.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown();
            WorkspaceNoteResponse result = winner.get(10, TimeUnit.SECONDS); await(committed);
            stale.get(10, TimeUnit.SECONDS);
            assertThat(result.version()).isEqualTo(2);
            assertThat(service.get(workspaceId, note.id(), owner)).isEqualTo(result);
        } finally { release.countDown(); }
    }

    @Test
    void membershipUpdateWaitsUntilAuthorizedNoteWriteCommits() throws Exception {
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1), attempting = new CountDownLatch(1), committed = new CountDownLatch(1);
        pauseFirstRead(locked, release, committed);
        try (ExecutorService first = executor("note-first"); ExecutorService second = executor("note-second")) {
            Future<?> write = first.submit(() -> check(editor, 1L)); await(locked);
            Future<?> revoke = second.submit(() -> new TransactionTemplate(transactions).executeWithoutResult(status -> {
                attempting.countDown(); jdbc.update("update WORKSPACE_MEMBER set STATUS='REMOVED' where ID=?", memberId);
                await(committed);
            }));
            await(attempting);
            assertThatThrownBy(() -> revoke.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); write.get(10, TimeUnit.SECONDS); revoke.get(10, TimeUnit.SECONDS);
            assertThat(service.get(workspaceId, note.id(), owner).version()).isEqualTo(2);
            assertThatThrownBy(() -> check(editor, 1L)).isInstanceOf(WorkspaceNotFoundException.class);
        } finally { release.countDown(); }
    }

    @Test
    void noteWriteBeforeWorkspaceDeleteIsIncludedInCleanup() throws Exception {
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1), attempting = new CountDownLatch(1), committed = new CountDownLatch(1);
        pauseFirstRead(locked, release, committed); observeSecondLock(attempting);
        try (ExecutorService first = executor("note-first"); ExecutorService second = executor("note-second")) {
            Future<?> write = first.submit(() -> check(editor, 1L)); await(locked);
            Future<?> delete = second.submit(() -> workspaceService.deleteForOwner(workspaceId, owner)); await(attempting);
            assertThatThrownBy(() -> delete.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); write.get(10, TimeUnit.SECONDS); delete.get(10, TimeUnit.SECONDS);
            assertThat(spaces.existsById(workspaceId)).isFalse();
            assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE where WORKSPACE_ID=?", Long.class, workspaceId)).isZero();
            assertThat(jdbc.queryForObject("select count(*) from WORKSPACE_NOTE_ITEM where NOTE_ID=?", Long.class, note.id())).isZero();
        } finally { release.countDown(); }
    }

    @Test
    void workspaceDeleteBeforeWriteRejectsAfterDeleteCommit() throws Exception {
        CountDownLatch locked = new CountDownLatch(1), release = new CountDownLatch(1), attempting = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = mockingDetails(invocation.getMock()).getMockCreationSettings().getDefaultAnswer().answer(invocation);
            if (Thread.currentThread().getName().equals("note-first")) { locked.countDown(); await(release); }
            return result;
        }).when(members).findForUpdate(anyLong(), anyLong());
        observeSecondLock(attempting);
        try (ExecutorService first = executor("note-first"); ExecutorService second = executor("note-second")) {
            Future<?> delete = first.submit(() -> workspaceService.deleteForOwner(workspaceId, owner)); await(locked);
            Future<?> write = second.submit(() -> assertThatThrownBy(() -> check(editor, 1L)).isInstanceOf(WorkspaceNotFoundException.class)); await(attempting);
            assertThatThrownBy(() -> write.get(150, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); delete.get(10, TimeUnit.SECONDS); write.get(10, TimeUnit.SECONDS);
        } finally { release.countDown(); }
    }

    private WorkspaceNoteResponse check(User user, Long version) {
        return service.setChecked(workspaceId, note.id(), note.items().getFirst().id(), new WorkspaceNoteCheckedRequest(version, true), user);
    }
    private void pauseFirstRead(CountDownLatch locked, CountDownLatch release, CountDownLatch committed) {
        AtomicBoolean firstCall = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (Thread.currentThread().getName().equals("note-first") && firstCall.getAndSet(false)) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCommit() { committed.countDown(); }
                });
                locked.countDown(); await(release);
            }
            return mockingDetails(invocation.getMock()).getMockCreationSettings().getDefaultAnswer().answer(invocation);
        }).when(notes).findWithItems(anyLong(), anyLong());
    }
    private void observeSecondLock(CountDownLatch attempting) {
        doAnswer(invocation -> {
            if (Thread.currentThread().getName().equals("note-second")) attempting.countDown();
            return mockingDetails(invocation.getMock()).getMockCreationSettings().getDefaultAnswer().answer(invocation);
        }).when(spaces).findForUpdate(anyLong());
    }
    private static ExecutorService executor(String name) { return Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, name)); }
    private static void await(CountDownLatch latch) {
        try { assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
    }
    private static void assertLockedBeforeOrdinaryRead(List<SqlEvent> events) {
        List<String> selects = events.stream().map(SqlEvent::sql).filter(sql -> sql.startsWith("select")).toList();
        assertThat(selects).hasSizeGreaterThanOrEqualTo(4);
        assertThat(selects.get(0)).contains("shared_workspace", "for update");
        assertThat(selects.get(1)).contains("shared_workspace", "for update");
        assertThat(selects.get(2)).contains("workspace_member", "for update");
        assertThat(selects.get(3)).contains("workspace_member", "for update");
    }
    record SqlEvent(String sql, String transaction, boolean readOnly) {}
    public static class SqlTrace implements StatementInspector {
        static final ThreadLocal<List<SqlEvent>> events = new ThreadLocal<>();
        @Override public String inspect(String sql) {
            if (events.get() != null) events.get().add(new SqlEvent(sql.toLowerCase(Locale.ROOT), TransactionSynchronizationManager.getCurrentTransactionName(), TransactionSynchronizationManager.isCurrentTransactionReadOnly()));
            return sql;
        }
    }
}
