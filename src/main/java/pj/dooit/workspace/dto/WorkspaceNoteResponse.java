package pj.dooit.workspace.dto;

import pj.dooit.workspace.domain.WorkspaceNote;
import java.time.LocalDateTime;
import java.util.List;

public record WorkspaceNoteResponse(Long id, Long workspaceId, String title, String body, long version,
                                    LocalDateTime createdAt, LocalDateTime updatedAt, List<ItemResponse> items) {
    public static WorkspaceNoteResponse from(WorkspaceNote note) {
        List<ItemResponse> items = note.getItems().stream().map(item -> new ItemResponse(item.getId(),
                item.getTitle(), item.isChecked(), item.getSortOrder(), item.getCreatedAt(), item.getUpdatedAt())).toList();
        return new WorkspaceNoteResponse(note.getId(), note.getWorkspace().getId(), note.getTitle(), note.getBody(),
                note.getVersion(), note.getCreatedAt(), note.getUpdatedAt(), items);
    }

    public record ItemResponse(Long id, String title, boolean checked, int sortOrder,
                               LocalDateTime createdAt, LocalDateTime updatedAt) {}
}
