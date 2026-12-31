package pj.dooit.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import pj.dooit.task.domain.TaskImage;

import java.util.Optional;

public interface TaskImageRepository extends JpaRepository<TaskImage, Long> {
    String OWNED_IMAGE = """
            from TaskImage i join i.task t join TaskImageReceipt r on r.task = t join r.owner u
            where t.id = :taskId and t.owner.id = :ownerId and u.id = :ownerId
              and u.accountType = pj.dooit.user.domain.AccountType.REGISTERED and u.mergedIntoUserId is null
              and t.scope = pj.dooit.common.domain.ResourceScope.PERSONAL and t.workspace is null and t.hasImage = true
            """;

    @Query("select i.taskId, i.mediaType, i.content " + OWNED_IMAGE)
    Optional<Photo> findPhoto(Long taskId, Long ownerId);

    @Query("select i.requestHash " + OWNED_IMAGE)
    Optional<String> findRequestHash(Long taskId, Long ownerId);

    record Photo(Long taskId, String mediaType, byte[] content) {}
}
