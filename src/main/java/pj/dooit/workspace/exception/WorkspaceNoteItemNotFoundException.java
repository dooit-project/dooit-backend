package pj.dooit.workspace.exception;

import pj.dooit.common.api.ErrorCode;

public class WorkspaceNoteItemNotFoundException extends RuntimeException {
    public WorkspaceNoteItemNotFoundException(long id) {
        super(ErrorCode.WORKSPACE_NOTE_ITEM_NOT_FOUND.getMessage());
    }
}
