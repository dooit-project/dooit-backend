package pj.dooit.task.controller;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.server.RequestPath;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import pj.dooit.common.api.ApiResponse;
import pj.dooit.common.api.ErrorCode;
import pj.dooit.task.exception.TaskImageException;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.concurrent.Semaphore;

@Component
@Order(Ordered.LOWEST_PRECEDENCE - 10)
@RequiredArgsConstructor
class TaskImageCapacity extends OncePerRequestFilter {
    private static final String SLOT = TaskImageCapacity.class.getName();
    private static final PathPattern UPLOAD = PathPatternParser.defaultInstance.parse("/api/v1/tasks/inbox-image");
    private static final PathPattern PHOTO = PathPatternParser.defaultInstance.parse("/api/v1/tasks/{id}/image");
    private final ObjectMapper mapper;
    private final Semaphore slots = new Semaphore(2);

    void acquire(HttpServletRequest request) {
        if (!slots.tryAcquire()) {
            throw new TaskImageException(ErrorCode.TASK_IMAGE_BUSY);
        }
        request.setAttribute(SLOT, this);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        // JSON 이외의 사진을 MVC multipart 파서가 임시 파일로 만들기 전에 거절한다.
        String contentType = request.getContentType();
        if (contentType != null && contentType.regionMatches(true, 0, "multipart/", 0, 10)) {
            RequestPath path = RequestPath.parse(request.getRequestURI(), request.getContextPath());
            if (UPLOAD.matches(path.pathWithinApplication()) || PHOTO.matches(path.pathWithinApplication())) {
                response.setStatus(HttpServletResponse.SC_UNSUPPORTED_MEDIA_TYPE);
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                mapper.writeValue(response.getOutputStream(), ApiResponse.failure(ErrorCode.TASK_IMAGE_UNSUPPORTED));
                return;
            }
        }
        try {
            chain.doFilter(request, response);
        } finally {
            // 응답 직렬화 및 예외 처리까지 끝난 뒤에만 슬롯을 반환한다.
            if (request.getAttribute(SLOT) == this) {
                request.removeAttribute(SLOT);
                slots.release();
            }
        }
    }
}
