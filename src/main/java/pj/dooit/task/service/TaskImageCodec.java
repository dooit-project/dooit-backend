package pj.dooit.task.service;

import org.springframework.stereotype.Component;
import pj.dooit.task.exception.TaskImageException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static pj.dooit.common.api.ErrorCode.INVALID_INPUT;
import static pj.dooit.common.api.ErrorCode.TASK_IMAGE_TOO_LARGE;

@Component
public class TaskImageCodec {
    public static final int MAX_BYTES = 4 * 1024 * 1024;

    public record Image(String mediaType, byte[] content) {}

    public Image sanitize(byte[] file) {
        if (file.length > MAX_BYTES) {
            throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
        }
        TaskImageContainer container = TaskImageContainer.inspect(file);
        BufferedImage image;
        try {
            image = read(container);
        } catch (TaskImageException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw new TaskImageException(INVALID_INPUT);
        }
        try {
            return new Image("image/" + container.format(), encode(container.format(), image));
        } catch (IOException e) {
            throw new TaskImageException(pj.dooit.common.api.ErrorCode.INTERNAL_ERROR);
        }
    }

    private BufferedImage read(TaskImageContainer container) throws IOException {
        ImageReader reader = ImageIO.getImageReadersByFormatName(container.format()).next();
        try (MemoryCacheImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(container.pixels()))) {
            reader.addIIOReadWarningListener((source, warning) -> {
                throw new TaskImageException(INVALID_INPUT);
            });
            reader.setInput(input, true, true);
            int width = container.width();
            int height = container.height();
            if (reader.getWidth(0) != width || reader.getHeight(0) != height) {
                throw new TaskImageException(INVALID_INPUT);
            }
            BufferedImage decoded = reader.read(0);
            if (decoded.getWidth() != width || decoded.getHeight() != height) {
                throw new TaskImageException(INVALID_INPUT);
            }
            int type = BufferedImage.TYPE_INT_RGB;
            if (decoded.getColorModel().hasAlpha()) {
                type = BufferedImage.TYPE_INT_ARGB;
            }
            BufferedImage pixels = new BufferedImage(width, height, type);
            int[] row = new int[width];
            for (int y = 0; y < height; y++) {
                decoded.getRGB(0, y, width, 1, row, 0, width);
                pixels.setRGB(0, y, width, 1, row, 0, width);
            }
            return pixels;
        } finally {
            reader.dispose();
        }
    }

    private byte[] encode(String format, BufferedImage pixels) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName(format).next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (BoundedOutput output = new BoundedOutput(bytes)) {
            writer.setOutput(output);
            writer.write(pixels);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    private static class BoundedOutput extends MemoryCacheImageOutputStream {
        BoundedOutput(ByteArrayOutputStream bytes) {
            super(bytes);
        }

        @Override
        public void write(int value) throws IOException {
            checkLength(1);
            super.write(value);
        }

        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            checkLength(length);
            super.write(data, offset, length);
        }

        private void checkLength(int length) throws IOException {
            if (getStreamPosition() + length > MAX_BYTES) {
                throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
            }
        }
    }
}
