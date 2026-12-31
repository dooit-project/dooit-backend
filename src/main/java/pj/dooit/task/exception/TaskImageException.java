package pj.dooit.task.exception;

import lombok.Getter;
import pj.dooit.common.api.ErrorCode;

@Getter
public class TaskImageException extends RuntimeException {
    private final ErrorCode errorCode;

    public TaskImageException(ErrorCode errorCode) {
        super(errorCode.getMessage());
        this.errorCode = errorCode;
    }
}
