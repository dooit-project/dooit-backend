package pj.dooit.task.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import pj.dooit.common.api.ApiResponse;
import pj.dooit.common.api.ErrorCode;
import pj.dooit.config.CorsConfig;
import pj.dooit.task.dto.TaskResponse;
import pj.dooit.task.exception.TaskImageException;
import pj.dooit.task.service.PersonalTaskAccess;
import pj.dooit.task.service.TaskImageCodec;
import pj.dooit.task.service.TaskImageService;
import pj.dooit.task.service.TaskImageUpload;

import java.util.Locale;

@RestController
@RequestMapping("/api/v1/tasks")
@RequiredArgsConstructor
@Tag(name = "v1 Task")
@SecurityRequirement(name = "bearerAuth")
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "잘못된 입력",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "인증 필요",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "등록 계정 필요",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "사진을 찾을 수 없음",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "처리 용량 또는 잠금 대기 초과",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
@io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "500", description = "서버 오류",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
public class TaskImageV1Controller {
    private final PersonalTaskAccess access;
    private final TaskImageCapacity capacity;
    private final TaskImageCodec codec;
    private final TaskImageService images;

    record ImageRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED, maxLength = TaskImageInput.MAX_BASE64_LENGTH) String imageBase64,
                        @Schema(maxLength = 255) String note) {}

    @Operation(summary = "개인 기록함에 사진 한 장 저장", description = "등록 계정 전용 PNG/JPEG 4 MiB 이하. 같은 키와 본문은 현재 상태로 재전송합니다.",
            parameters = @Parameter(name = CorsConfig.IDEMPOTENCY_KEY_HEADER, in = ParameterIn.HEADER, required = true,
                    description = "소문자 UUID v4"),
            requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true,
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ImageRequest.class))))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "새 기록 또는 재전송", useReturnTypeSchema = true)
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "기존 키와 다른 본문",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "413", description = "용량 또는 해상도 초과",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "415", description = "지원하지 않는 형식",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    @PostMapping("/inbox-image")
    public ResponseEntity<ApiResponse<TaskResponse>> create(@AuthenticationPrincipal Jwt jwt, HttpServletRequest request) {
        Long ownerId = access.registeredOwnerId(jwt);
        capacity.acquire(request);
        TaskImageInput input = TaskImageInput.read(request);
        TaskImageUpload upload = TaskImageUpload.prepare(input.key(), input.file(), input.note(), codec);
        TaskImageService.Saved result = save(ownerId, upload);
        ResponseEntity.BodyBuilder response = ResponseEntity.status(HttpStatus.CREATED);
        if (result.replayed()) {
            response.header(CorsConfig.IDEMPOTENCY_REPLAYED_HEADER, "true");
        }
        return response.body(ApiResponse.success(result.task()));
    }

    private TaskImageService.Saved save(Long ownerId, TaskImageUpload upload) {
        try {
            return images.create(ownerId, upload);
        } catch (DataIntegrityViolationException e) {
            // 실패한 트랜잭션이 끝난 뒤 이 키의 승자만 한 번 확인한다.
            if (e.getCause() instanceof ConstraintViolationException constraint
                    && constraint.getConstraintName() != null
                    && constraint.getConstraintName().toUpperCase(Locale.ROOT).contains("UK_TASK_IMAGE_OWNER_KEY")) {
                return images.recover(ownerId, upload);
            }
            throw e;
        }
    }

    @Operation(summary = "개인 Task의 사진 조회", description = "현재 등록 계정 본인의 정제된 사진만 반환합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "개인 사진", useReturnTypeSchema = true)
    @GetMapping("/{id}/image")
    public ResponseEntity<ApiResponse<TaskImageService.Photo>> get(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long id, HttpServletRequest request) {
        Long ownerId = access.registeredOwnerId(jwt);
        if (id <= 0 || request.getQueryString() != null) {
            throw new TaskImageException(ErrorCode.INVALID_INPUT);
        }
        capacity.acquire(request);
        TaskImageService.Photo photo = images.get(id, ownerId);
        return ResponseEntity.ok(ApiResponse.success(photo));
    }

    @ExceptionHandler(TaskImageException.class)
    ResponseEntity<ApiResponse<?>> imageError(TaskImageException error) {
        ErrorCode code = error.getErrorCode();
        return ResponseEntity.status(code.getStatus()).body(ApiResponse.failure(code));
    }

    @ExceptionHandler({PessimisticLockingFailureException.class, jakarta.persistence.LockTimeoutException.class,
            jakarta.persistence.PessimisticLockException.class, org.springframework.dao.QueryTimeoutException.class})
    ResponseEntity<ApiResponse<?>> busy() {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(ApiResponse.failure(ErrorCode.TASK_IMAGE_BUSY));
    }
}
