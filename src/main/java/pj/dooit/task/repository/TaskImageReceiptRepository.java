package pj.dooit.task.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import pj.dooit.task.domain.TaskImageReceipt;

import java.util.Optional;

public interface TaskImageReceiptRepository extends JpaRepository<TaskImageReceipt, Long> {
    Optional<TaskImageReceipt> findByOwnerIdAndKeyHash(Long ownerId, String keyHash);
}
