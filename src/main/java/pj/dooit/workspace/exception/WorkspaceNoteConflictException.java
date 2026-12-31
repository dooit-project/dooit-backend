package pj.dooit.workspace.exception;

import pj.dooit.common.api.ErrorCode;

public class WorkspaceNoteConflictException extends RuntimeException {
    public WorkspaceNoteConflictException() {
        super(ErrorCode.WORKSPACE_NOTE_CONFLICT.getMessage());
    }
}
