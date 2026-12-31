package pj.dooit.workspace.exception;

import pj.dooit.common.api.ErrorCode;

public class WorkspaceNoteNotFoundException extends RuntimeException {
    public WorkspaceNoteNotFoundException(long id) {
        super(ErrorCode.WORKSPACE_NOTE_NOT_FOUND.getMessage());
    }
}
