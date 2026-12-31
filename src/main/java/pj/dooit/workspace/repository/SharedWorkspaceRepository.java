package pj.dooit.workspace.repository;

import pj.dooit.workspace.domain.SharedWorkspace;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;
import java.util.Optional;

public interface SharedWorkspaceRepository extends JpaRepository<SharedWorkspace, Long> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select w.id from SharedWorkspace w where w.id = :id")
    Optional<Long> findForUpdate(Long id);
}
