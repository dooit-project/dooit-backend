package pj.dooit.task.controller;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import pj.dooit.config.CorsConfig;
import pj.dooit.task.domain.TaskImageNote;
import pj.dooit.task.exception.TaskImageException;
import pj.dooit.task.service.TaskImageCodec;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Enumeration;
import java.util.regex.Pattern;

import static pj.dooit.common.api.ErrorCode.*;

record TaskImageInput(String key, byte[] file, String note) {
    static final int MAX_REQUEST_BYTES = 5_600_000;
    static final int MAX_BASE64_LENGTH = 4 * ((TaskImageCodec.MAX_BYTES + 2) / 3);
    private static final Pattern KEY = Pattern.compile("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}");
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build();

    @Override
    public String toString() {
        return "TaskImageInput[REDACTED]";
    }

    static TaskImageInput read(HttpServletRequest request) {
        String key = request.getHeader(CorsConfig.IDEMPOTENCY_KEY_HEADER);
        if (request.getQueryString() != null || key == null || !KEY.matcher(key).matches()
                || multiple(request, CorsConfig.IDEMPOTENCY_KEY_HEADER)) {
            throw new TaskImageException(INVALID_INPUT);
        }
        requireJson(request);
        if (request.getContentLengthLong() > MAX_REQUEST_BYTES) {
            throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
        }
        try {
            byte[] body = request.getInputStream().readNBytes(MAX_REQUEST_BYTES + 1);
            if (body.length > MAX_REQUEST_BYTES) {
                throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
            }
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString();
            try (JsonParser parser = JSON.createParser(json)) {
                return parse(key, parser);
            }
        } catch (IOException | JacksonException e) {
            throw new TaskImageException(INVALID_INPUT);
        }
    }

    private static boolean multiple(HttpServletRequest request, String name) {
        Enumeration<String> values = request.getHeaders(name);
        if (!values.hasMoreElements()) {
            return false;
        }
        values.nextElement();
        return values.hasMoreElements();
    }

    private static void requireJson(HttpServletRequest request) {
        String encoding = request.getHeader(HttpHeaders.CONTENT_ENCODING);
        if (encoding != null && !"identity".equalsIgnoreCase(encoding)
                || multiple(request, HttpHeaders.CONTENT_ENCODING) || multiple(request, HttpHeaders.CONTENT_TYPE)
                || request.getContentType() == null) {
            throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
        }
        try {
            MediaType type = MediaType.parseMediaType(request.getContentType());
            if (!MediaType.APPLICATION_JSON.equalsTypeAndSubtype(type)
                    || type.getCharset() != null && !StandardCharsets.UTF_8.equals(type.getCharset())) {
                throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
            }
        } catch (IllegalArgumentException e) {
            throw new TaskImageException(TASK_IMAGE_UNSUPPORTED);
        }
    }

    private static TaskImageInput parse(String key, JsonParser parser) {
        if (parser.nextToken() != JsonToken.START_OBJECT) {
            throw new TaskImageException(INVALID_INPUT);
        }
        String image = null;
        String note = null;
        while (parser.nextToken() == JsonToken.PROPERTY_NAME) {
            String name = parser.currentName();
            JsonToken value = parser.nextToken();
            if ("imageBase64".equals(name) && value == JsonToken.VALUE_STRING) {
                image = parser.getString();
            } else if ("note".equals(name) && value == JsonToken.VALUE_STRING) {
                String text = parser.getString();
                if (!TaskImageNote.isValid(text)) {
                    throw new TaskImageException(INVALID_INPUT);
                }
                if (!text.isBlank()) {
                    note = text;
                }
            } else if (!"note".equals(name) || value != JsonToken.VALUE_NULL) {
                throw new TaskImageException(INVALID_INPUT);
            }
        }
        if (!parser.hasToken(JsonToken.END_OBJECT) || parser.nextToken() != null || image == null || image.isEmpty()) {
            throw new TaskImageException(INVALID_INPUT);
        }
        if (image.length() > MAX_BASE64_LENGTH) {
            throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
        }
        try {
            byte[] file = Base64.getDecoder().decode(image);
            if (file.length > TaskImageCodec.MAX_BYTES) {
                throw new TaskImageException(TASK_IMAGE_TOO_LARGE);
            }
            if (!Base64.getEncoder().encodeToString(file).equals(image)) {
                throw new TaskImageException(INVALID_INPUT);
            }
            return new TaskImageInput(key, file, note);
        } catch (IllegalArgumentException e) {
            throw new TaskImageException(INVALID_INPUT);
        }
    }
}
