package pj.dooit.task.controller;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MvcResult;
import pj.dooit.task.domain.TaskImage;
import pj.dooit.task.domain.TaskImageReceipt;
import pj.dooit.task.repository.TaskImageReceiptRepository;
import pj.dooit.task.repository.TaskImageRepository;
import pj.dooit.user.domain.User;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

class TaskImageTransactionIntegrationTest extends TaskImageFixture {
    @Autowired TransactionTemplate transactions;
    @Autowired EntityManager entityManager;
    @MockitoSpyBean TaskImageRepository images;
    @MockitoSpyBean TaskImageReceiptRepository receipts;

    @Test
    void failureAfterTaskInsertLeavesNoTask() throws Exception {
        User owner = user();
        doAnswer(invocation -> {
            assertThat(count("select count(*) from task where owner_user_id=?", owner.getId())).isOne();
            throw new IllegalStateException("synthetic failure");
        }).when(images).saveAndFlush(any(TaskImage.class));
        call(token(owner), upload(key(), image("png", 1, 1), "after task"), 500);
        assertRows(owner.getId(), 0, 0);
    }

    @Test
    void failureAfterImageFlushRollsBackEverything() throws Exception {
        User owner = user();
        doAnswer(invocation -> {
            assertThat(count("select count(*) from task_image i join task t on i.task_id=t.id where owner_user_id=?",
                    owner.getId())).isOne();
            throw new IllegalStateException("synthetic failure");
        }).when(receipts).saveAndFlush(any(TaskImageReceipt.class));
        call(token(owner), upload(key(), image("png", 1, 1), "after image"), 500);
        assertRows(owner.getId(), 0, 0);
    }

    @Test
    void lockTimeoutBeforeCommitReturnsBusyWithoutWrites() throws Exception {
        User owner = user();
        doThrow(new CannotAcquireLockException("test timeout")).when(receipts).saveAndFlush(any(TaskImageReceipt.class));
        assertThat(call(token(owner), upload(key(), image("png", 1, 1), null), 503).path("code").asInt()).isEqualTo(20007);
        assertRows(owner.getId(), 0, 0);
    }

    @Test
    void uniqueOwnerKeyConflictRollsBackLoserBeforeRecoveringWinner() throws Exception {
        User owner = user();
        String token = token(owner);
        String key = key();
        byte[] file = image("png", 1, 1);
        long winner = id(call(token, upload(key, file, "note"), 201));
        // 정상 경로의 사용자 잠금을 유지하면서 첫 영수증 조회만 놓쳐 실제 H2 UNIQUE 위반을 유도한다.
        AtomicBoolean miss = new AtomicBoolean(true);
        doAnswer(invocation -> {
            if (miss.getAndSet(false)) {
                return Optional.empty();
            }
            assertRows(owner.getId(), 1, 0);
            return entityManager.createQuery("""
                    select r from TaskImageReceipt r where r.owner.id = :owner and r.keyHash = :key""",
                    TaskImageReceipt.class).setParameter("owner", owner.getId())
                    .setParameter("key", (String) invocation.getArgument(1)).getResultStream().findFirst();
        }).when(receipts).findByOwnerIdAndKeyHash(any(), any());
        assertThat(id(call(token, upload(key, file, "note"), 201))).isEqualTo(winner);
        assertThat(miss).isFalse();
        assertRows(owner.getId(), 1, 0);
    }

    @Test
    void concurrentRetryWaitsForOwnerLockAndReplaysCommittedTask() throws Exception {
        User owner = user();
        String token = token(owner);
        String key = key();
        byte[] file = image("png", 1, 1);
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Callable<MvcResult> send = () -> mvc.perform(upload(key, file, "retry")
                .header("Authorization", "Bearer " + token)).andReturn();
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            Future<?> blocker = pool.submit(() -> transactions.executeWithoutResult(status -> {
                users.findWithLockById(owner.getId()).orElseThrow();
                locked.countDown();
                try {
                    assertThat(release.await(12, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
            }));
            Future<MvcResult> first;
            Future<MvcResult> second;
            try {
                assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
                first = pool.submit(send);
                second = pool.submit(send);
                await().atMost(Duration.ofSeconds(5)).until(() ->
                        count("select count(*) from information_schema.sessions where blocker_id is not null") == 2);
                assertRows(owner.getId(), 0, 0);
                assertThat(call(token, upload(key(), file, null), 503).path("code").asInt()).isEqualTo(20007);
            } finally {
                release.countDown();
            }
            blocker.get(6, TimeUnit.SECONDS);
            MvcResult one = first.get(6, TimeUnit.SECONDS);
            MvcResult two = second.get(6, TimeUnit.SECONDS);
            List<MvcResult> responses = List.of(one, two);
            for (MvcResult result : responses) {
                assertThat(result.getResponse().getStatus()).as("upload exception %s", result.getResolvedException()).isEqualTo(201);
            }
            assertThat(responses).extracting(r -> r.getResponse().getHeader("Idempotency-Replayed"))
                    .containsExactlyInAnyOrder(null, "true");
            assertThat(id(mapper.readTree(one.getResponse().getContentAsByteArray()).path("data")))
                    .isEqualTo(id(mapper.readTree(two.getResponse().getContentAsByteArray()).path("data")));
        }
        call(token, upload(key, file, "retry"), 201);
        assertRows(owner.getId(), 1, 0);
    }
}
