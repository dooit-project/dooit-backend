package pj.dooit.workspace.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import pj.dooit.workspace.domain.WorkspaceNote;

import java.util.List;
import java.util.Optional;

public interface WorkspaceNoteRepository extends JpaRepository<WorkspaceNote, Long> {
    @Query("select distinct n from WorkspaceNote n left join fetch n.items where n.workspace.id = :workspaceId order by n.createdAt, n.id")
    List<WorkspaceNote> findAllWithItems(Long workspaceId);

    @Query("select n from WorkspaceNote n left join fetch n.items where n.workspace.id = :workspaceId and n.id = :noteId")
    Optional<WorkspaceNote> findWithItems(Long workspaceId, Long noteId);
}
