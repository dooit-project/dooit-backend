package pj.dooit.task.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import pj.dooit.auth.service.CurrentUserService;
import pj.dooit.task.service.TaskService;
import pj.dooit.user.domain.User;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class TaskImageGuestPromotionIntegrationTest extends TaskImageFixture {
    @Autowired JwtEncoder encoder;
    @MockitoSpyBean TaskService tasks;

    static final class Pause {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);

        void block() {
            entered.countDown();
            try {
                assertThat(resume.await(12, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    // 실제 인증 프록시의 읽기 트랜잭션이 반환된 뒤에만 테스트 스레드를 정지한다.
    static class AfterAuthentication extends CurrentUserService {
        static final ThreadLocal<Pause> pause = new ThreadLocal<>();
        private final CurrentUserService delegate;

        AfterAuthentication(CurrentUserService delegate) {
            super(null);
            this.delegate = delegate;
        }

        @Override
        @Transactional(propagation = Propagation.NOT_SUPPORTED)
        public User requireUser(Jwt jwt) {
            User user = delegate.requireUser(jwt);
            Pause gate = pause.get();
            if (gate != null) {
                assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
                gate.block();
            }
            return user;
        }
    }

    @TestConfiguration
    static class Config {
        @Bean
        @Primary
        CurrentUserService afterAuth(@Qualifier("currentUserService") CurrentUserService delegate) {
            return new AfterAuthentication(delegate);
        }
    }

    private JsonNode promote(String guest) throws Exception {
        return call(guest, json(post(AUTH + "/register"), Map.of("email", key() + "@example.com",
                "password", "test12345", "displayName", "promoted")), 201);
    }

    private String withoutType(long ownerId) {
        JwtClaimsSet claims = JwtClaimsSet.builder().subject(Long.toString(ownerId)).issuer("https://dooit.test")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(300)).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"inbox", "search", "detail", "update", "delete"})
    void promotionAndImageCommitBeforeGuestLockDenyWholeTask(String operation) throws Exception {
        JsonNode guest = call(null, post(AUTH + "/guest"), 201);
        String g = guest.path("accessToken").asString();
        long owner = id(guest.path("user"));
        byte[] file = image("png", 2, 2);
        long ordinary = id(call(g, json(post(TASKS), Map.of("title", "before", "allDay", false)), 201));
        call(g, json(put(TASKS + "/" + ordinary), Map.of("title", "guest edit", "allDay", false)), 200);
        assertThat(call(g, get(TASKS + "/inbox"), 200).toString()).contains("guest edit");
        assertThat(call(g, upload(key(), file, null), 403).path("code").asInt()).isEqualTo(11003);
        call(g, get(TASKS + "/" + ordinary + "/image"), 403);

        long predicted = db.queryForObject("""
                select identity_base from information_schema.columns
                where table_name='TASK' and column_name='ID'""", Long.class);
        String path = TASKS + "/" + predicted;
        String note = "private-" + key();
        MockHttpServletRequestBuilder delayed = switch (operation) {
            case "inbox" -> get(TASKS + "/inbox");
            case "search" -> get(TASKS + "/search").param("q", note);
            case "detail" -> get(path);
            case "update" -> json(put(path), Map.of("title", "unexpected", "allDay", false));
            case "delete" -> delete(path);
            default -> throw new AssertionError(operation);
        };
        Pause gate = new Pause();
        String registered;
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<JsonNode> pending = executor.submit(() -> {
                AfterAuthentication.pause.set(gate);
                try {
                    return call(g, delayed, 401);
                } finally {
                    AfterAuthentication.pause.remove();
                }
            });
            try {
                assertThat(gate.entered.await(6, TimeUnit.SECONDS)).isTrue();
                JsonNode promoted = promote(g);
                assertThat(id(promoted.path("user"))).isEqualTo(owner);
                registered = promoted.path("accessToken").asString();
                assertThat(id(call(registered, upload(key(), file, note), 201))).isEqualTo(predicted);
                assertRows(owner, 1, 0);
            } finally {
                gate.resume.countDown();
            }
            JsonNode error = pending.get(6, TimeUnit.SECONDS);
            assertThat(error.path("code").asInt()).isEqualTo(11002);
            assertThat(error.toString()).doesNotContain(note, "캡처한 이미지", "hasImage", "highlight", "imageBase64");
        }
        assertThat(call(registered, get(TASKS + "/inbox"), 200).toString()).contains("guest edit", note);
        assertThat(call(registered, get(TASKS + "/search").param("q", note), 200).toString()).contains(note, "hasImage");
        assertThat(call(registered, get(path), 200).path("description").asString()).isEqualTo(note);
        call(registered, get(path + "/image"), 200);
        for (String stale : List.of(g, withoutType(owner))) {
            call(stale, get(TASKS + "/inbox"), 401);
            call(stale, get(path + "/image"), 401);
            call(stale, upload(key(), file, note), 401);
        }
        assertRows(owner, 1, 0);
    }

    @Test
    void guestLockAndDtoCommitBeforePromotionAndStaleReplayFailsClosed() throws Exception {
        JsonNode guest = call(null, post(AUTH + "/guest"), 201);
        String g = guest.path("accessToken").asString();
        long owner = id(guest.path("user"));
        long plain = id(call(g, json(post(TASKS), Map.of("title", "allowed", "allDay", false)), 201));
        String checklist = TASKS + "/" + plain + "/checklist-items";
        String key = key();
        Map<String, String> item = Map.of("title", "before promotion");
        long created = id(call(g, json(post(checklist), item).header("Idempotency-Key", key), 201));
        assertThat(id(call(g, json(post(checklist), item).header("Idempotency-Key", key), 201))).isEqualTo(created);
        Pause gate = new Pause();
        AtomicBoolean committed = new AtomicBoolean();
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    committed.set(true);
                }
            });
            gate.block();
            return result;
        }).when(tasks).getInboxTasksForOwner(any());

        String registered;
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<JsonNode> read = executor.submit(() -> call(g, get(TASKS + "/inbox"), 200));
            Future<JsonNode> promotion;
            try {
                assertThat(gate.entered.await(6, TimeUnit.SECONDS)).isTrue();
                promotion = executor.submit(() -> promote(g));
                await().atMost(Duration.ofSeconds(6)).until(() ->
                        count("select count(*) from information_schema.sessions where blocker_id is not null") == 1);
                assertThat(committed).isFalse();
                assertThat(promotion.isDone()).isFalse();
            } finally {
                gate.resume.countDown();
            }
            JsonNode result = promotion.get(6, TimeUnit.SECONDS);
            assertThat(committed).isTrue();
            assertThat(id(result.path("user"))).isEqualTo(owner);
            registered = result.path("accessToken").asString();
            assertThat(read.get(6, TimeUnit.SECONDS).toString()).contains("allowed").doesNotContain("hasImage");
        }
        long photo = id(call(registered, upload(key(), image("png", 1, 1), "after"), 201));
        String path = TASKS + "/" + photo;
        call(g, json(post(checklist), item).header("Idempotency-Key", key), 401);
        call(g, json(post(checklist), Map.of("title", "other")).header("Idempotency-Key", key), 401);
        call(g, get("/api/v1/dday-goals/1/tasks"), 401);
        call(g, json(put(TASKS + "/today-order"), Map.of("date", DAY, "orderedTaskIds", List.of(photo))), 401);
        call(g, patch(path + "/dday-goal").param("ddayGoalId", "1"), 401);
        assertThat(call(registered, get(path), 200).path("description").asString()).isEqualTo("after");
        call(registered, delete(TASKS + "/" + plain), 200);
        call(registered, json(post(checklist), item).header("Idempotency-Key", key), 404);
        assertRows(owner, 1, 0);
    }
}
