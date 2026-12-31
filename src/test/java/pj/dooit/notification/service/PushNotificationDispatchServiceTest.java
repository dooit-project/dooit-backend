package pj.dooit.notification.service;

import pj.dooit.Constant;
import pj.dooit.notification.config.PushNotificationProvider;
import pj.dooit.notification.config.PushNotificationProperties;
import pj.dooit.notification.domain.PushDeviceToken;
import pj.dooit.notification.domain.PushNotificationStatus;
import pj.dooit.notification.domain.PushPlatform;
import pj.dooit.notification.repository.PushDeviceTokenRepository;
import pj.dooit.task.domain.TaskType;
import pj.dooit.task.domain.Task;
import pj.dooit.task.dto.TaskNotificationCandidateResponse;
import pj.dooit.task.dto.TaskResponse;
import pj.dooit.task.service.TaskService;
import pj.dooit.user.domain.User;
import pj.dooit.workspace.domain.SharedWorkspace;
import pj.dooit.workspace.domain.WorkspaceMember;
import pj.dooit.workspace.domain.WorkspaceMemberStatus;
import pj.dooit.workspace.domain.WorkspaceRole;
import pj.dooit.workspace.repository.WorkspaceMemberRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class PushNotificationDispatchServiceTest {

    @Mock
    PushDeviceTokenRepository pushDeviceTokenRepository;

    @Mock
    PushNotificationHistoryService pushNotificationHistoryService;

    @Mock
    TaskService taskService;

    @Mock
    ExpoPushClient expoPushClient;

    @Mock
    WorkspaceMemberRepository workspaceMemberRepository;

    @Test
    @DisplayName("push가 비활성화되어 있으면 발송 후보를 조회하지 않는다")
    void dispatchDueNotifications_skip_disabled() {
        PushNotificationDispatchService service = service(false, Duration.ofMinutes(10));

        int sentCount = service.dispatchDueNotifications();

        assertThat(sentCount).isZero();
        then(pushDeviceTokenRepository).should(never()).findDistinctActiveOwners();
    }

    @Test
    @DisplayName("look-ahead window 안의 후보를 활성 token으로 발송하고 성공 이력을 기록한다")
    void dispatchDueNotifications_success() {
        PushNotificationDispatchService service = service(true, Duration.ofMinutes(10));
        User owner = owner();
        PushDeviceToken token = token(owner);
        TaskNotificationCandidateResponse candidate = candidate(LocalDateTime.now(Constant.ZONE).plusMinutes(5));
        given(pushDeviceTokenRepository.findDistinctActiveOwners()).willReturn(List.of(owner));
        given(pushDeviceTokenRepository.findByOwnerIdAndActiveTrueOrderByLastRegisteredAtDescIdDesc(1L))
                .willReturn(List.of(token));
        given(taskService.getNotificationCandidatesForOwner(any(), any(), any())).willReturn(List.of(candidate));
        given(workspaceMemberRepository.findByUserIdAndStatusOrderByIdAsc(1L, WorkspaceMemberStatus.ACTIVE))
                .willReturn(List.of());
        given(pushNotificationHistoryService.shouldSkipServerPush(owner, 42L, null, null)).willReturn(false);
        given(pushNotificationHistoryService.serverIdempotencyKey(42L, null, null)).willReturn("SERVER:42");
        given(expoPushClient.send(any())).willReturn(ExpoPushTicket.success("ticket-42"));

        int sentCount = service.dispatchDueNotifications();

        assertThat(sentCount).isEqualTo(1);
        ArgumentCaptor<ExpoPushMessage> messageCaptor = ArgumentCaptor.forClass(ExpoPushMessage.class);
        then(expoPushClient).should(times(1)).send(messageCaptor.capture());
        assertThat(messageCaptor.getValue().to()).isEqualTo("ExponentPushToken[token]");
        assertThat(messageCaptor.getValue().body()).isEqualTo("알림 대상");
        ArgumentCaptor<PushNotificationHistoryRecordCommand> commandCaptor =
                ArgumentCaptor.forClass(PushNotificationHistoryRecordCommand.class);
        then(pushNotificationHistoryService).should(times(1)).recordForOwner(commandCaptor.capture(), any());
        assertThat(commandCaptor.getValue().status()).isEqualTo(PushNotificationStatus.SUCCESS);
        assertThat(commandCaptor.getValue().idempotencyKey()).isEqualTo("SERVER:42");
    }

    @Test
    @DisplayName("ACTIVE workspace 멤버에게 workspace 알림 후보를 자동 발송한다")
    void dispatchDueNotifications_success_workspaceCandidate() {
        PushNotificationDispatchService service = service(true, Duration.ofMinutes(10));
        User recipient = owner();
        PushDeviceToken token = token(recipient);
        WorkspaceMember member = activeWorkspaceMember(recipient);
        TaskNotificationCandidateResponse candidate = candidate(84L, LocalDateTime.now(Constant.ZONE).plusMinutes(5));
        given(pushDeviceTokenRepository.findDistinctActiveOwners()).willReturn(List.of(recipient));
        given(pushDeviceTokenRepository.findByOwnerIdAndActiveTrueOrderByLastRegisteredAtDescIdDesc(1L))
                .willReturn(List.of(token));
        given(taskService.getNotificationCandidatesForOwner(any(), any(), any())).willReturn(List.of());
        given(workspaceMemberRepository.findByUserIdAndStatusOrderByIdAsc(1L, WorkspaceMemberStatus.ACTIVE))
                .willReturn(List.of(member));
        given(taskService.getNotificationCandidatesForWorkspace(any(), any(), any(), any())).willReturn(List.of(candidate));
        given(pushNotificationHistoryService.shouldSkipServerPush(recipient, 84L, null, null)).willReturn(false);
        given(pushNotificationHistoryService.serverIdempotencyKey(84L, null, null)).willReturn("SERVER:84");
        given(expoPushClient.send(any())).willReturn(ExpoPushTicket.success("ticket-84"));

        int sentCount = service.dispatchDueNotifications();

        assertThat(sentCount).isEqualTo(1);
        ArgumentCaptor<ExpoPushMessage> messageCaptor = ArgumentCaptor.forClass(ExpoPushMessage.class);
        then(expoPushClient).should(times(1)).send(messageCaptor.capture());
        assertThat(messageCaptor.getValue().data()).containsEntry("workspaceId", 100L);
        ArgumentCaptor<PushNotificationHistoryRecordCommand> commandCaptor =
                ArgumentCaptor.forClass(PushNotificationHistoryRecordCommand.class);
        then(pushNotificationHistoryService).should(times(1)).recordForOwner(commandCaptor.capture(), any());
        assertThat(commandCaptor.getValue().taskId()).isEqualTo(84L);
        assertThat(commandCaptor.getValue().idempotencyKey()).isEqualTo("SERVER:84");
    }

    @Test
    @DisplayName("이미 성공 이력이 있는 후보는 발송하지 않는다")
    void dispatchDueNotifications_skip_successHistory() {
        PushNotificationDispatchService service = service(true, Duration.ofMinutes(10));
        User owner = owner();
        given(pushDeviceTokenRepository.findDistinctActiveOwners()).willReturn(List.of(owner));
        given(pushDeviceTokenRepository.findByOwnerIdAndActiveTrueOrderByLastRegisteredAtDescIdDesc(1L))
                .willReturn(List.of(token(owner)));
        given(taskService.getNotificationCandidatesForOwner(any(), any(), any()))
                .willReturn(List.of(candidate(LocalDateTime.now(Constant.ZONE).plusMinutes(5))));
        given(workspaceMemberRepository.findByUserIdAndStatusOrderByIdAsc(1L, WorkspaceMemberStatus.ACTIVE))
                .willReturn(List.of());
        given(pushNotificationHistoryService.shouldSkipServerPush(owner, 42L, null, null)).willReturn(true);

        int sentCount = service.dispatchDueNotifications();

        assertThat(sentCount).isZero();
        then(expoPushClient).should(never()).send(any());
    }

    @Test
    @DisplayName("workspace 후보도 같은 수신자의 성공 이력이 있으면 다시 발송하지 않는다")
    void dispatchDueNotifications_skip_workspaceSuccessHistory() {
        PushNotificationDispatchService service = service(true, Duration.ofMinutes(10));
        User recipient = owner();
        given(pushDeviceTokenRepository.findDistinctActiveOwners()).willReturn(List.of(recipient));
        given(pushDeviceTokenRepository.findByOwnerIdAndActiveTrueOrderByLastRegisteredAtDescIdDesc(1L))
                .willReturn(List.of(token(recipient)));
        given(taskService.getNotificationCandidatesForOwner(any(), any(), any())).willReturn(List.of());
        given(workspaceMemberRepository.findByUserIdAndStatusOrderByIdAsc(1L, WorkspaceMemberStatus.ACTIVE))
                .willReturn(List.of(activeWorkspaceMember(recipient)));
        given(taskService.getNotificationCandidatesForWorkspace(any(), any(), any(), any()))
                .willReturn(List.of(candidate(84L, LocalDateTime.now(Constant.ZONE).plusMinutes(5))));
        given(pushNotificationHistoryService.shouldSkipServerPush(recipient, 84L, null, null)).willReturn(true);

        int sentCount = service.dispatchDueNotifications();

        assertThat(sentCount).isZero();
        then(expoPushClient).should(never()).send(any());
    }


    private PushNotificationDispatchService service(boolean enabled, Duration lookAheadWindow) {
        return new PushNotificationDispatchService(
                new PushNotificationProperties(
                        enabled,
                        PushNotificationProvider.EXPO,
                        "https://example.com/push",
                        null,
                        Duration.ofMinutes(1),
                        lookAheadWindow
                ),
                pushDeviceTokenRepository,
                pushNotificationHistoryService,
                taskService,
                expoPushClient,
                workspaceMemberRepository
        );
    }

    @Test
    void personalImageRemainsLocalWithoutPushOrHistory() {
        User owner = owner();
        Task task = Task.builder().owner(owner).title("photo").type(TaskType.TODO)
                .startAt(LocalDateTime.now(Constant.ZONE).plusMinutes(3)).notificationEnabled(true).build();
        task.markNewImage();
        ReflectionTestUtils.setField(task, "id", 42L);
        TaskNotificationCandidateResponse candidate = TaskNotificationCandidateResponse.from(task, true);
        assertThat(candidate.suppressLocalNotification()).isFalse();
        assertThat(candidate.task().hasImage()).isTrue();
        given(pushDeviceTokenRepository.findDistinctActiveOwners()).willReturn(List.of(owner));
        given(pushDeviceTokenRepository.findByOwnerIdAndActiveTrueOrderByLastRegisteredAtDescIdDesc(1L))
                .willReturn(List.of(token(owner)));
        given(taskService.getNotificationCandidatesForOwner(any(), any(), any())).willReturn(List.of(candidate));
        given(workspaceMemberRepository.findByUserIdAndStatusOrderByIdAsc(1L, WorkspaceMemberStatus.ACTIVE))
                .willReturn(List.of());
        assertThat(service(true, Duration.ofMinutes(10)).dispatchDueNotifications()).isZero();
        then(expoPushClient).shouldHaveNoInteractions();
        then(pushNotificationHistoryService).shouldHaveNoInteractions();
    }

    private User owner() {
        User owner = new User("push-owner@example.com", "encoded-password", "Push 사용자");
        ReflectionTestUtils.setField(owner, "id", 1L);
        ReflectionTestUtils.setField(owner, "timeZone", "Asia/Seoul");
        return owner;
    }

    private PushDeviceToken token(User owner) {
        PushDeviceToken token = new PushDeviceToken(
                owner,
                PushPlatform.EXPO,
                "ExponentPushToken[token]",
                "1.0.0",
                "iPhone"
        );
        ReflectionTestUtils.setField(token, "id", 10L);
        return token;
    }

    private TaskNotificationCandidateResponse candidate(LocalDateTime scheduledAt) {
        return candidate(42L, scheduledAt);
    }

    private TaskNotificationCandidateResponse candidate(Long taskId, LocalDateTime scheduledAt) {
        return new TaskNotificationCandidateResponse(
                "task:%d".formatted(taskId),
                taskId,
                scheduledAt,
                null,
                null,
                null,
                true,
                TaskResponse.builder()
                        .id(taskId)
                        .type(TaskType.TODO)
                        .title("알림 대상")
                        .startAt(scheduledAt)
                        .build()
        );
    }

    private WorkspaceMember activeWorkspaceMember(User user) {
        SharedWorkspace workspace = new SharedWorkspace("공유 일정", null, user);
        ReflectionTestUtils.setField(workspace, "id", 100L);
        WorkspaceMember member = new WorkspaceMember(
                workspace,
                user,
                WorkspaceRole.EDITOR,
                WorkspaceMemberStatus.ACTIVE,
                user
        );
        ReflectionTestUtils.setField(member, "id", 200L);
        return member;
    }
}
