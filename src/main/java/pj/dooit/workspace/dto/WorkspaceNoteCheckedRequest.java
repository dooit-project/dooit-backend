package pj.dooit.workspace.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import tools.jackson.databind.annotation.JsonDeserialize;

public record WorkspaceNoteCheckedRequest(
        @NotNull @Positive @JsonDeserialize(using = WorkspaceNoteJsonInput.Integer.class) Long expectedVersion,
        @NotNull @JsonDeserialize(using = WorkspaceNoteJsonInput.Bool.class) Boolean checked
) {}
