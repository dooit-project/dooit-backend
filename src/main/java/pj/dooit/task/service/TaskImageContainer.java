package pj.dooit.task.service;

import pj.dooit.task.exception.TaskImageException;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

import static pj.dooit.common.api.ErrorCode.*;

/** ImageIO가 무시할 수 있는 잘림과 경고를 검사하고 압축 메타데이터는 reader에 전달하지 않는다. */
record TaskImageContainer(String format, int width, int height, byte[] pixels) {
    private static final long PNG = 0x89504e470d0a1a0aL;

    static TaskImageContainer inspect(byte[] file) {
        ByteBuffer bytes = ByteBuffer.wrap(file);
        if (file.length >= 8 && bytes.getLong(0) == PNG) {
            return png(bytes);
        }
        if (file.length >= 2 && bytes.getShort(0) == (short) 0xffd8) {
            return jpeg(bytes);
        }
        throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
    }

    private static void dimensions(int width, int height) {
        require(width > 0 && height > 0);
        if (width > 4096 || height > 4096 || (long) width * height > 6_000_000) {
            throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
        }
    }

    private static TaskImageContainer png(ByteBuffer bytes) {
        byte[] file = bytes.array();
        ByteArrayOutputStream clean = new ByteArrayOutputStream();
        clean.write(file, 0, 8);
        bytes.position(8);
        int width = 0;
        int height = 0;
        int bits = 0;
        int color = 0;
        int palette = 0;
        boolean transparency = false;
        boolean interlaced = false;
        boolean dataEnded = false;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        CRC32 crc = new CRC32();
        while (bytes.remaining() >= 12) {
            int start = bytes.position();
            int length = bytes.getInt();
            require(length >= 0 && length <= bytes.remaining() - 8);
            crc.reset();
            crc.update(file, start + 4, length + 4);
            require((int) crc.getValue() == bytes.getInt(start + 8 + length));
            for (int index = start + 4; index < start + 8; index++) {
                int letter = file[index] & 0xdf;
                require(letter >= 'A' && letter <= 'Z');
            }
            require((file[start + 6] & 0x20) == 0);
            String type = new String(file, start + 4, 4, StandardCharsets.US_ASCII);
            require(start != 8 || "IHDR".equals(type));
            bytes.position(start + 12 + length);
            if (!"IDAT".equals(type) && data.size() > 0) {
                dataEnded = true;
            }
            switch (type) {
                case "IHDR" -> {
                    require(start == 8 && length == 13);
                    width = bytes.getInt(start + 8);
                    height = bytes.getInt(start + 12);
                    dimensions(width, height);
                    int depth = file[start + 16] & 255;
                    color = file[start + 17] & 255;
                    int channels = switch (color) {
                        case 0, 3 -> 1;
                        case 2 -> 3;
                        case 4 -> 2;
                        case 6 -> 4;
                        default -> throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
                    };
                    require(depth == 8 || depth == 16 && color != 3
                            || (color == 0 || color == 3) && (depth == 1 || depth == 2 || depth == 4));
                    bits = channels * depth;
                    require(file[start + 18] == 0 && file[start + 19] == 0);
                    require(file[start + 20] == 0 || file[start + 20] == 1);
                    interlaced = file[start + 20] == 1;
                }
                case "PLTE" -> {
                    require(data.size() == 0 && palette == 0 && !transparency && color != 0 && color != 4);
                    require(length > 0 && length <= 768 && length % 3 == 0);
                    palette = length / 3;
                    require(color != 3 || palette <= (1 << bits));
                }
                case "tRNS" -> {
                    require(data.size() == 0 && !transparency);
                    require(color == 0 && length == 2 || color == 2 && length == 6
                            || color == 3 && length > 0 && length <= palette);
                    transparency = true;
                }
                case "acTL", "fcTL", "fdAT" -> throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
                case "IDAT" -> {
                    require(!dataEnded && (color != 3 || palette > 0));
                    data.write(file, start + 8, length);
                }
                case "IEND" -> {
                    require(length == 0 && !bytes.hasRemaining() && data.size() > 0);
                    checkScanlines(data.toByteArray(), width, height, bits, interlaced);
                    clean.write(file, start, 12);
                    return new TaskImageContainer("png", width, height, clean.toByteArray());
                }
                default -> {
                    require(type.charAt(0) >= 'a' && type.charAt(0) <= 'z');
                    continue;
                }
            }
            clean.write(file, start, length + 12);
        }
        throw new TaskImageException(INVALID_INPUT);
    }

    // ImageIO는 마지막 픽셀 뒤의 zlib 체크섬이나 여분의 압축 데이터를 확인하지 않을 수 있다.
    private static void checkScanlines(byte[] compressed, int width, int height, int bits, boolean interlaced) {
        try (Inflater stream = new Inflater()) {
            stream.setInput(compressed);
            byte[] row = new byte[1 + (width * bits + 7) / 8];
            if (interlaced) {
                int[][] adam7 = {{0,0,8,8}, {4,0,8,8}, {0,4,4,8}, {2,0,4,4}, {0,2,2,4}, {1,0,2,2}, {0,1,1,2}};
                for (int[] pass : adam7) {
                    int columns = Math.ceilDiv(width - pass[0], pass[2]);
                    int rows = Math.ceilDiv(height - pass[1], pass[3]);
                    if (columns > 0) {
                        readRows(stream, row, rows, 1 + (columns * bits + 7) / 8);
                    }
                }
            } else {
                readRows(stream, row, height, row.length);
            }
            require(stream.inflate(row, 0, 1) == 0 && stream.finished() && stream.getRemaining() == 0);
        } catch (DataFormatException e) {
            throw new TaskImageException(INVALID_INPUT);
        }
    }

    private static void readRows(Inflater stream, byte[] row, int rows, int length) throws DataFormatException {
        for (int y = 0; y < rows; y++) {
            int offset = 0;
            while (offset < length) {
                int count = stream.inflate(row, offset, length - offset);
                require(count > 0);
                offset += count;
            }
            require((row[0] & 255) <= 4);
        }
    }

    private static TaskImageContainer jpeg(ByteBuffer bytes) {
        byte[] file = bytes.array();
        ByteArrayOutputStream clean = new ByteArrayOutputStream();
        clean.write(file, 0, 2);
        int width = 0;
        int height = 0;
        int scans = 0;
        int pos = 2;
        while (pos < file.length) {
            int start = pos;
            require((file[pos++] & 255) == 255);
            while (pos < file.length && (file[pos] & 255) == 255) {
                pos++;
            }
            require(pos < file.length);
            int marker = file[pos++] & 255;
            if (marker == 0xd9) {
                require(scans > 0 && pos == file.length);
                clean.write(file, start, pos - start);
                return new TaskImageContainer("jpeg", width, height, clean.toByteArray());
            }
            require(pos + 2 <= file.length);
            int length = Short.toUnsignedInt(bytes.getShort(pos));
            require(length >= 2 && pos + length <= file.length);
            if (marker == 0xfe || marker >= 0xe0 && marker <= 0xef) {
                if (marker == 0xe2 && length >= 6 && bytes.getInt(pos + 2) == 0x4d504600) {
                    throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
                }
                pos += length;
                continue;
            }
            if (marker >= 0xc0 && marker <= 0xcf && marker != 0xc4) {
                if (width != 0 || marker > 0xc2) {
                    throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
                }
                require(length >= 8);
                height = Short.toUnsignedInt(bytes.getShort(pos + 3));
                width = Short.toUnsignedInt(bytes.getShort(pos + 5));
                dimensions(width, height);
                int components = file[pos + 7] & 255;
                if (file[pos + 2] != 8 || components != 1 && components != 3) {
                    throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
                }
                require(length == 8 + 3 * components);
            } else {
                require(marker == 0xc4 || marker == 0xdb || marker == 0xdd || marker == 0xda);
            }
            pos += length;
            if (marker == 0xda) {
                require(width > 0 && length >= 8);
                scans++;
                pos = scanEnd(file, pos);
            }
            clean.write(file, start, pos - start);
        }
        throw new TaskImageException(INVALID_INPUT);
    }

    private static int scanEnd(byte[] file, int start) {
        for (int pos = start; pos + 1 < file.length; pos++) {
            if ((file[pos] & 255) != 255) {
                continue;
            }
            int marker = file[pos + 1] & 255;
            if (marker == 0 || marker >= 0xd0 && marker <= 0xd7) {
                pos++;
                continue;
            }
            require(pos > start);
            return pos;
        }
        throw new TaskImageException(INVALID_INPUT);
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new TaskImageException(INVALID_INPUT);
        }
    }
}
