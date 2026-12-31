package pj.dooit.workspace.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;
import java.util.List;

public record WorkspaceNoteReplaceRequest(
        @NotNull @Positive @JsonDeserialize(using = WorkspaceNoteJsonInput.Integer.class) Long expectedVersion,
        @NotBlank @Size(max = 100) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String title,
        @Size(max = 4000) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String body,
        @NotNull @Size(max = 100) List<@NotNull @Valid Item> items
) {
    public record Item(
            @Positive @JsonDeserialize(using = WorkspaceNoteJsonInput.Integer.class) Long id,
            @NotBlank @Size(max = 120) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String title,
            @NotNull @JsonDeserialize(using = WorkspaceNoteJsonInput.Bool.class) Boolean checked
    ) {}
}
