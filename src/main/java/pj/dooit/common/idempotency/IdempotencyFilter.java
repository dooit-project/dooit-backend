package pj.dooit.common.idempotency;

import pj.dooit.Constant;
import pj.dooit.auth.exception.GuestSessionExpiredException;
import pj.dooit.task.exception.TaskNotFoundException;
import pj.dooit.task.service.PersonalTaskAccess;
import pj.dooit.task.service.TaskChecklistItemService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import pj.dooit.common.api.ErrorCode;
import pj.dooit.config.CorsConfig;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 15)
public class IdempotencyFilter extends OncePerRequestFilter {

    private static final Duration RETENTION = Duration.ofHours(24);
    private static final int MAX_KEY_LENGTH = 160;
    private static final List<Pattern> IDEMPOTENT_POST_PATHS = List.of(
            Pattern.compile("^/api/v1/auth/guest$"),
            Pattern.compile("^/api/v1/tasks$"),
            Pattern.compile("^/api/v1/goals/\\d+/tasks$"),
            Pattern.compile("^/api/v1/tasks/\\d+/checklist-items$"),
            Pattern.compile("^/api/v1/tasks/quick-capture$"),
            Pattern.compile("^/api/v1/task-templates$"),
            Pattern.compile("^/api/v1/task-templates/\\d+/tasks$"),
            Pattern.compile("^/api/v1/dday-goals$"),
            Pattern.compile("^/api/v1/dday-goals/\\d+/tasks$"),
            Pattern.compile("^/api/v1/workspaces$"),
            Pattern.compile("^/api/v1/workspaces/\\d+/members$"),
            Pattern.compile("^/api/v1/workspaces/\\d+/tasks$"),
            Pattern.compile("^/api/v1/workspaces/\\d+/dday-goals$")
    );

    private final IdempotencyRecordRepository repository;
    private final JwtDecoder jwtDecoder;
    private final ObjectProvider<PersonalTaskAccess> access;
    private final ObjectProvider<TaskChecklistItemService> checklists;
    // 잠금을 제거하면 기존 대기자와 새 요청이 서로 다른 잠금으로 실행될 수 있다.
    // 고정 크기 stripe는 잠금 수를 제한하면서 같은 key의 모든 요청을 직렬화한다.
    // 서로 다른 key의 hash 충돌은 직렬화만 추가하며 replay 범위에는 영향을 주지 않는다.
    private final Object[] locks = java.util.stream.IntStream.range(0, 256)
            .mapToObj(ignored -> new Object()).toArray();

    @Autowired
    public IdempotencyFilter(
            ObjectProvider<IdempotencyRecordRepository> repositoryProvider,
            ObjectProvider<JwtDecoder> jwtDecoderProvider,
            ObjectProvider<PersonalTaskAccess> access,
            ObjectProvider<TaskChecklistItemService> checklists
    ) {
        this.repository = repositoryProvider.getIfAvailable();
        this.jwtDecoder = jwtDecoderProvider.getIfAvailable();
        this.access = access;
        this.checklists = checklists;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String key = request.getHeader(CorsConfig.IDEMPOTENCY_KEY_HEADER);
        return key == null
                || repository == null
                || key.isBlank()
                || key.length() > MAX_KEY_LENGTH
                || !"POST".equalsIgnoreCase(request.getMethod())
                || IDEMPOTENT_POST_PATHS.stream().noneMatch(pattern -> pattern.matcher(applicationPath(request)).matches());
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        String path = applicationPath(request);
        boolean personal = !path.startsWith("/api/v1/workspaces") && !path.equals("/api/v1/auth/guest");
        Jwt jwt = verifiedJwt(request);
        if (personal && jwt == null) {
            filterChain.doFilter(request, response);
            return;
        }
        CachedBodyHttpServletRequest cachedRequest = new CachedBodyHttpServletRequest(request);
        String idempotencyKey = request.getHeader(CorsConfig.IDEMPOTENCY_KEY_HEADER).trim();
        String scopeKey;
        if (jwt != null) {
            scopeKey = "USER:" + jwt.getSubject();
        } else {
            scopeKey = "UNAUTH:" + clientSignal(request);
        }
        String method = request.getMethod().toUpperCase();
        String requestHash = sha256(cachedRequest.cachedBody());
        String lockKey = scopeKey + ":" + method + ":" + path + ":" + idempotencyKey;
        Object lock = locks[Math.floorMod(lockKey.hashCode(), locks.length)];

        synchronized (lock) {
            IdempotencyRecord existing = repository
                    .findByScopeKeyAndHttpMethodAndRequestPathAndIdempotencyKey(
                            scopeKey,
                            method,
                            path,
                            idempotencyKey
                    )
                    .orElse(null);
            if (existing != null) {
                ErrorCode failure = replayFailure(personal, jwt, path, existing, requestHash);
                if (failure != null) {
                    writeFailure(response, failure);
                    return;
                }
                replay(existing, response);
                return;
            }

            ContentCachingResponseWrapper responseWrapper = new ContentCachingResponseWrapper(response);
            filterChain.doFilter(cachedRequest, responseWrapper);
            if (HttpStatus.valueOf(responseWrapper.getStatus()).is2xxSuccessful()) {
                repository.save(new IdempotencyRecord(
                        scopeKey,
                        method,
                        path,
                        idempotencyKey,
                        requestHash,
                        responseWrapper.getStatus(),
                        responseWrapper.getContentType(),
                        responseBody(responseWrapper),
                        LocalDateTime.now(Constant.ZONE).plus(RETENTION)
                ));
            }
            responseWrapper.copyBodyToResponse();
        }
    }

    private void replay(IdempotencyRecord existing, HttpServletResponse response) throws IOException {
        response.setStatus(existing.getStatusCode());
        response.setHeader(CorsConfig.IDEMPOTENCY_REPLAYED_HEADER, "true");
        String contentType = existing.getContentType() == null ? MediaType.APPLICATION_JSON_VALUE : existing.getContentType();
        response.setContentType(contentType);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(existing.getResponseBody());
    }

    private ErrorCode replayFailure(boolean personal, Jwt jwt, String path, IdempotencyRecord record, String hash) {
        if (!personal) {
            return compareHash(record, hash);
        }
        try {
            return access.getObject().withOwner(jwt, owner -> {
                if (path.endsWith("/checklist-items")) {
                    Long taskId = Long.valueOf(path.split("/")[4]);
                    checklists.getObject().checkCreateAccess(taskId, owner);
                }
                return compareHash(record, hash);
            });
        } catch (GuestSessionExpiredException e) {
            return ErrorCode.GUEST_SESSION_EXPIRED;
        } catch (AuthenticationException e) {
            return ErrorCode.UNAUTHORIZED;
        } catch (TaskNotFoundException e) {
            return ErrorCode.TASK_NOT_FOUND;
        } catch (AccessDeniedException e) {
            return ErrorCode.FORBIDDEN;
        }
    }

    private ErrorCode compareHash(IdempotencyRecord record, String hash) {
        if (!record.getRequestHash().equals(hash)) {
            return ErrorCode.IDEMPOTENCY_KEY_REUSED;
        }
        return null;
    }

    private void writeFailure(HttpServletResponse response, ErrorCode failure) throws IOException {
        response.setStatus(failure.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("""
                {"status":"fail","data":null,"error":{"code":%d,"message":"%s"},"timestamp":"%s"}"""
                .formatted(
                        failure.getCode(),
                        failure.getMessage(),
                        LocalDateTime.now(Constant.ZONE)
                ));
    }

    private String responseBody(ContentCachingResponseWrapper responseWrapper) {
        return new String(responseWrapper.getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private String applicationPath(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }

    private Jwt verifiedJwt(HttpServletRequest request) {
        String authorization = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (jwtDecoder == null || authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        try {
            return jwtDecoder.decode(authorization.substring(7));
        } catch (JwtException | IllegalArgumentException ignored) {
            return null;
        }
    }

    private String clientSignal(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
    }

    private String sha256(byte[] body) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", e);
        }
    }
}
