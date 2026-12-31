package pj.dooit.task.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public record TaskImageUpload(String keyHash, String requestHash, String note, TaskImageCodec.Image image) {
    @Override
    public String toString() {
        return "TaskImageUpload[REDACTED]";
    }

    public static TaskImageUpload prepare(String key, byte[] file, String note, TaskImageCodec codec) {
        TaskImageCodec.Image image = codec.sanitize(file);
        MessageDigest digest = sha256();
        String keyHash = HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.US_ASCII)));
        digest.update((byte) 1);
        digest.update(length(file.length));
        digest.update(file);
        if (note == null) {
            digest.update(length(-1));
        } else {
            byte[] bytes = note.getBytes(StandardCharsets.UTF_8);
            digest.update(length(bytes.length));
            digest.update(bytes);
        }
        return new TaskImageUpload(keyHash, HexFormat.of().formatHex(digest.digest()), note, image);
    }

    private static byte[] length(int value) {
        return ByteBuffer.allocate(Integer.BYTES).putInt(value).array();
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
