package pj.dooit.workspace.repository;

import pj.dooit.workspace.domain.WorkspaceMember;
import pj.dooit.workspace.domain.WorkspaceMemberStatus;
import pj.dooit.workspace.domain.WorkspaceRole;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface WorkspaceMemberRepository extends JpaRepository<WorkspaceMember, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m.id from WorkspaceMember m where m.workspace.id = :workspaceId and m.user.id = :userId")
    Optional<Long> findForUpdate(Long workspaceId, Long userId);

    @EntityGraph(attributePaths = {"workspace", "user"})
    List<WorkspaceMember> findByUserIdAndStatusOrderByIdAsc(Long userId, WorkspaceMemberStatus status);

    @EntityGraph(attributePaths = {"workspace", "user"})
    List<WorkspaceMember> findByWorkspaceIdAndStatusOrderByIdAsc(Long workspaceId, WorkspaceMemberStatus status);

    List<WorkspaceMember> findByWorkspaceIdOrderByIdAsc(Long workspaceId);

    @EntityGraph(attributePaths = {"workspace", "user"})
    Optional<WorkspaceMember> findByWorkspaceIdAndUserId(Long workspaceId, Long userId);

    @EntityGraph(attributePaths = {"workspace", "user"})
    Optional<WorkspaceMember> findByIdAndWorkspaceId(Long id, Long workspaceId);

    boolean existsByWorkspaceIdAndRoleAndStatus(Long workspaceId, WorkspaceRole role, WorkspaceMemberStatus status);
}
