package pj.dooit.task.controller;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import pj.dooit.common.api.ErrorCode;
import pj.dooit.task.exception.TaskImageException;
import pj.dooit.task.service.TaskImageCodec;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Random;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static pj.dooit.common.api.ErrorCode.*;
import static pj.dooit.task.controller.TaskImageFixture.image;
import static pj.dooit.task.controller.TaskImageFixture.key;

class TaskImageInputTest {
    private final TaskImageCodec codec = new TaskImageCodec();

    @Test
    void checksPngCrcAndZlibAndRejectsTruncatedJpegOrTrailingBytes() throws Exception {
        byte[] png = image("png", 4, 3);
        byte[] jpeg = image("jpeg", 4, 3);
        reject(Arrays.copyOf(png, png.length - 1), INVALID_INPUT);
        reject(Arrays.copyOf(jpeg, jpeg.length - 2), INVALID_INPUT);
        reject(Arrays.copyOf(jpeg, jpeg.length + 1), INVALID_INPUT);
        reject(Arrays.copyOf(png, png.length + 1), INVALID_INPUT);
        reject(chunk(png, "acTL", new byte[8]), TASK_IMAGE_UNSUPPORTED);
        reject("<html>not a photo</html>".getBytes(StandardCharsets.US_ASCII), TASK_IMAGE_UNSUPPORTED);
        int length = ByteBuffer.wrap(png).getInt(33);
        png[40 + length] ^= 1;
        reject(png, INVALID_INPUT);
        checksum(png, 37, length + 4);
        reject(png, INVALID_INPUT);
    }

    @Test
    void stripsTextAndExifBeforeSavingPixels() throws Exception {
        byte[] secret = "comment\0synthetic-secret".getBytes(StandardCharsets.US_ASCII);
        byte[] png = chunk(image("png", 4, 3), "tEXt", secret);
        byte[] jpeg = image("jpeg", 4, 3);
        byte[] exif = "Exif\0\0synthetic-secret".getBytes(StandardCharsets.US_ASCII);
        byte[] tagged = ByteBuffer.allocate(jpeg.length + exif.length + 4).put(jpeg, 0, 2)
                .putShort((short) 0xffe1).putShort((short) (exif.length + 2)).put(exif)
                .put(jpeg, 2, jpeg.length - 2).array();
        for (byte[] file : new byte[][] {png, tagged}) {
            byte[] cleaned = codec.sanitize(file).content();
            assertThat(new String(cleaned, StandardCharsets.ISO_8859_1)).doesNotContain("synthetic-secret", "Exif");
            BufferedImage result = ImageIO.read(new ByteArrayInputStream(cleaned));
            assertThat(result.getWidth()).isEqualTo(4);
            assertThat(result.getHeight()).isEqualTo(3);
            assertThat(result.getRGB(0, 0) & 255).isBetween(200, 208);
        }
    }

    @Test
    void checksDimensionsBeforeRasterAllocationAndBoundsOutput() throws Exception {
        assertThat(codec.sanitize(image("png", 4096, 1)).mediaType()).isEqualTo("image/png");
        reject(image("png", 1, 4097), TASK_IMAGE_TOO_LARGE);
        assertThat(codec.sanitize(image("jpeg", 3000, 2000)).mediaType()).isEqualTo("image/jpeg");
        reject(image("jpeg", 3000, 2001), TASK_IMAGE_TOO_LARGE);
        BufferedImage indexed = new BufferedImage(1850, 1800, BufferedImage.TYPE_BYTE_INDEXED);
        new Random(42).nextBytes(((DataBufferByte) indexed.getRaster().getDataBuffer()).getData());
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (MemoryCacheImageOutputStream stream = new MemoryCacheImageOutputStream(buffer)) {
            ImageIO.write(indexed, "png", stream);
        }
        assertThat(buffer.size()).isLessThan(TaskImageCodec.MAX_BYTES);
        reject(buffer.toByteArray(), TASK_IMAGE_TOO_LARGE);
    }

    @Test
    void enforcesStreamAndFileLimitsWithUnknownOrUnderstatedLength() throws Exception {
        byte[] png = image("png", 2, 2);
        byte[] exact = chunk(png, "ruSt", new byte[TaskImageCodec.MAX_BYTES - png.length - 12]);
        String json = "{\"imageBase64\":\"" + Base64.getEncoder().encodeToString(exact) + "\"}";
        assertThat(Base64.getEncoder().encodeToString(exact)).hasSize(5_592_408);
        String padded = json + " ".repeat(TaskImageInput.MAX_REQUEST_BYTES - json.length());
        TaskImageInput input = TaskImageInput.read(request(padded, -1));
        assertThat(input.file()).hasSize(TaskImageCodec.MAX_BYTES);
        assertThat(codec.sanitize(input.file()).content().length).isLessThan(1000);
        reject(request(padded + " ", -1), TASK_IMAGE_TOO_LARGE);
        reject(request(padded + " ", 1), TASK_IMAGE_TOO_LARGE);
        reject(request("{}", TaskImageInput.MAX_REQUEST_BYTES + 1), TASK_IMAGE_TOO_LARGE);
        byte[] over = chunk(png, "ruSt", new byte[TaskImageCodec.MAX_BYTES - png.length - 11]);
        reject(request("{\"imageBase64\":\"" + Base64.getEncoder().encodeToString(over) + "\"}", -1), TASK_IMAGE_TOO_LARGE);
    }

    static byte[] chunk(byte[] png, String type, byte[] data) {
        byte[] output = ByteBuffer.allocate(png.length + data.length + 12).put(png, 0, 33)
                .putInt(data.length).put(type.getBytes(StandardCharsets.US_ASCII)).put(data).putInt(0)
                .put(png, 33, png.length - 33).array();
        checksum(output, 37, data.length + 4);
        return output;
    }

    private static void checksum(byte[] bytes, int start, int length) {
        CRC32 checksum = new CRC32();
        checksum.update(bytes, start, length);
        ByteBuffer.wrap(bytes).putInt(start + length, (int) checksum.getValue());
    }

    private MockHttpServletRequest request(String json, long length) {
        MockHttpServletRequest request = new MockHttpServletRequest() {
            @Override
            public long getContentLengthLong() {
                return length;
            }
        };
        request.setContentType("application/json");
        request.addHeader("Idempotency-Key", key());
        request.setContent(json.getBytes(StandardCharsets.UTF_8));
        return request;
    }

    private void reject(MockHttpServletRequest request, ErrorCode expected) {
        assertThatThrownBy(() -> TaskImageInput.read(request)).isInstanceOf(TaskImageException.class)
                .extracting("errorCode").isEqualTo(expected);
    }

    private void reject(byte[] file, ErrorCode expected) {
        assertThatThrownBy(() -> codec.sanitize(file)).isInstanceOf(TaskImageException.class)
                .extracting("errorCode").isEqualTo(expected);
    }
}
