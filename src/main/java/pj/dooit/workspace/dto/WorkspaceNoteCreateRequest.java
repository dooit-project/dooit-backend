package pj.dooit.workspace.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;
import java.util.List;

public record WorkspaceNoteCreateRequest(
        @NotBlank @Size(max = 100) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String title,
        @Size(max = 4000) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String body,
        @Size(max = 100) List<@NotNull @Valid Item> items
) {
    public record Item(
            @NotBlank @Size(max = 120) @JsonDeserialize(using = WorkspaceNoteJsonInput.Text.class) String title
    ) {}
}
