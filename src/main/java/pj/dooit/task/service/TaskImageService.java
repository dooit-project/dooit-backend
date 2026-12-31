package pj.dooit.task.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pj.dooit.common.api.ErrorCode;
import pj.dooit.common.idempotency.IdempotencyKeyReusedException;
import pj.dooit.task.domain.Task;
import pj.dooit.task.domain.TaskImage;
import pj.dooit.task.domain.TaskImageReceipt;
import pj.dooit.task.dto.TaskResponse;
import pj.dooit.task.exception.TaskImageException;
import pj.dooit.task.exception.TaskNotFoundException;
import pj.dooit.task.repository.TaskImageReceiptRepository;
import pj.dooit.task.repository.TaskImageRepository;
import pj.dooit.user.domain.AccountType;
import pj.dooit.user.domain.User;
import pj.dooit.user.repository.UserRepository;

import java.util.Base64;

@Service
@RequiredArgsConstructor
public class TaskImageService {
    private final EntityManager entityManager;
    private final UserRepository users;
    private final TaskCreationService creation;
    private final TaskImageRepository images;
    private final TaskImageReceiptRepository receipts;
    private final TaskService tasks;

    public record Saved(TaskResponse task, boolean replayed) {}
    public record Photo(Long taskId, String mediaType, String imageBase64) {
        @Override
        public String toString() {
            return "Photo[REDACTED]";
        }
    }

    @Transactional
    public Saved create(Long ownerId, TaskImageUpload upload) {
        User owner = lockOwner(ownerId);
        TaskImageReceipt receipt = receipts.findByOwnerIdAndKeyHash(ownerId, upload.keyHash()).orElse(null);
        if (receipt != null) {
            return replay(owner, receipt, upload.requestHash());
        }

        Task task = creation.createInboxImage(owner, upload.note());
        TaskImageCodec.Image image = upload.image();
        images.saveAndFlush(new TaskImage(task, image.mediaType(), image.content(), upload.requestHash()));
        receipts.saveAndFlush(new TaskImageReceipt(owner, upload.keyHash(), task));
        return new Saved(TaskResponse.from(task), false);
    }

    @Transactional
    public Saved recover(Long ownerId, TaskImageUpload upload) {
        User owner = lockOwner(ownerId);
        TaskImageReceipt receipt = receipts.findByOwnerIdAndKeyHash(ownerId, upload.keyHash())
                .orElseThrow(() -> new TaskImageException(ErrorCode.TASK_IMAGE_BUSY));
        return replay(owner, receipt, upload.requestHash());
    }

    private User lockOwner(Long ownerId) {
        User owner = users.findWithLockById(ownerId)
                .orElseThrow(() -> new AuthenticationCredentialsNotFoundException("인증이 필요합니다."));
        entityManager.refresh(owner, LockModeType.PESSIMISTIC_WRITE);
        if (!ownerId.equals(owner.getId()) || owner.getAccountType() != AccountType.REGISTERED
                || owner.getMergedIntoUserId() != null) {
            throw new AuthenticationCredentialsNotFoundException("인증이 필요합니다.");
        }
        return owner;
    }

    private Saved replay(User owner, TaskImageReceipt receipt, String hash) {
        if (receipt.getTask() == null) {
            throw new TaskImageException(ErrorCode.TASK_NOT_FOUND);
        }
        Long taskId = receipt.getTask().getId();
        String saved = images.findRequestHash(taskId, owner.getId()).orElseThrow(() -> new TaskNotFoundException(taskId));
        if (!saved.equals(hash)) {
            throw new IdempotencyKeyReusedException();
        }
        return new Saved(tasks.getTaskForOwner(taskId, owner), true);
    }

    @Transactional(readOnly = true)
    public Photo get(Long taskId, Long ownerId) {
        TaskImageRepository.Photo row = images.findPhoto(taskId, ownerId)
                .orElseThrow(() -> new TaskNotFoundException(taskId));
        return new Photo(row.taskId(), row.mediaType(), Base64.getEncoder().encodeToString(row.content()));
    }
}
