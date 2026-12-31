package pj.dooit.task.domain;

import java.nio.charset.StandardCharsets;

public final class TaskImageNote {
    private static final int MAX_LENGTH = 255;

    private TaskImageNote() {}

    public static boolean isValid(String note) {
        // Use the same UTF-16 limit for uploads and edits, including surrogate pairs.
        return note == null || (note.length() <= MAX_LENGTH && StandardCharsets.UTF_8.newEncoder().canEncode(note));
    }
}
