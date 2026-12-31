package pj.dooit.auth.controller;

import pj.dooit.auth.dto.AuthenticatedUserResponse;
import pj.dooit.auth.dto.LogoutRequest;
import pj.dooit.auth.dto.PasswordResetConfirmRequest;
import pj.dooit.auth.dto.PasswordResetRequest;
import pj.dooit.auth.dto.PasswordResetRequestResponse;
import pj.dooit.auth.dto.PasswordResetVerifyRequest;
import pj.dooit.auth.dto.PasswordResetVerifyResponse;
import pj.dooit.auth.dto.RefreshRequest;
import pj.dooit.auth.dto.RegisterRequest;
import pj.dooit.auth.dto.LoginRequest;
import pj.dooit.auth.dto.TokenResponse;
import pj.dooit.common.api.ApiResponse;
import pj.dooit.auth.service.AuthService;
import pj.dooit.auth.service.CurrentUserService;
import pj.dooit.auth.service.GuestAccountRateLimiter;
import pj.dooit.auth.service.PasswordResetService;
import pj.dooit.user.domain.AccountType;
import pj.dooit.user.domain.User;
import pj.dooit.user.dto.UserResponse;
import pj.dooit.user.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "v1 Auth", description = "모바일 JWT 인증 API")
@ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "400",
                description = "요청값 검증 실패",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))
        ),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "401",
                description = "인증 실패 또는 인증 필요",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))
        ),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "409",
                description = "이미 가입된 이메일",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))
        ),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "500",
                description = "서버 오류",
                content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class))
        )
})
public class AuthController {

    private final UserService userService;
    private final AuthService authService;
    private final CurrentUserService currentUserService;
    private final JwtDecoder jwtDecoder;
    private final GuestAccountRateLimiter guestAccountRateLimiter;
    private final PasswordResetService passwordResetService;

    @Operation(summary = "회원가입", description = "이메일, 비밀번호, 표시 이름으로 모바일 API 사용자를 생성합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/register")
    public ResponseEntity<ApiResponse<?>> register(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody RegisterRequest request
    ) {
        AuthService.JwtTokenPrincipal guestPrincipal = guestPrincipal(authorization);
        if (guestPrincipal != null) {
            TokenResponse response = authService.promoteGuest(guestPrincipal, request);
            return ResponseEntity.status(HttpStatus.CREATED)
                    .body(ApiResponse.success(response));
        }

        UserResponse response = userService.register(request);

        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(response));
    }

    @Operation(summary = "게스트 계정 생성", description = "로그인 없이 사용할 수 있는 서버 발급형 게스트 계정과 Bearer access token을 생성합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/guest")
    public ResponseEntity<ApiResponse<TokenResponse>> guest(HttpServletRequest request) {
        guestAccountRateLimiter.assertGuestCreationAllowed(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(authService.createGuest()));
    }

    @Operation(summary = "게스트 토큰 갱신", description = "유효한 게스트 Bearer token으로 같은 게스트 사용자 id의 access token을 재발급합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/guest/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refreshGuest(
            @RequestHeader(value = "Authorization", required = false) String authorization
    ) {
        return ResponseEntity.ok(ApiResponse.success(authService.refreshGuest(guestPrincipal(authorization))));
    }

    @Operation(summary = "로그인", description = "이메일과 비밀번호로 Bearer access token을 발급합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<TokenResponse>> login(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @Valid @RequestBody LoginRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(authService.login(guestPrincipal(authorization), request)));
    }

    @Operation(summary = "등록 계정 token 갱신", description = "refresh token을 회전하고 새 access token과 refresh token을 반환합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/refresh")
    public ResponseEntity<ApiResponse<TokenResponse>> refresh(@Valid @RequestBody RefreshRequest request) {
        return ResponseEntity.ok(ApiResponse.success(authService.refresh(request)));
    }

    @Operation(
            summary = "로그아웃",
            description = "현재 사용자 refresh session을 폐기합니다.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody(required = false) LogoutRequest request
    ) {
        User user = currentUserService.requireUser(jwt);
        authService.logout(request, user);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @Operation(summary = "비밀번호 재설정 요청", description = "가입 여부 노출 없이 비밀번호 재설정 요청을 접수하고 등록 계정에만 재설정 메일을 발송합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/password-reset/request")
    public ResponseEntity<ApiResponse<PasswordResetRequestResponse>> requestPasswordReset(
            @Valid @RequestBody PasswordResetRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(passwordResetService.requestReset(request)));
    }

    @Operation(summary = "비밀번호 재설정 token 검증", description = "비밀번호 재설정 token이 만료 또는 사용 전인지 확인합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/password-reset/verify")
    public ResponseEntity<ApiResponse<PasswordResetVerifyResponse>> verifyPasswordReset(
            @Valid @RequestBody PasswordResetVerifyRequest request
    ) {
        return ResponseEntity.ok(ApiResponse.success(passwordResetService.verify(request)));
    }

    @Operation(summary = "비밀번호 재설정 확정", description = "유효한 재설정 token으로 새 비밀번호를 저장하고 token을 사용 처리합니다.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200", description = "요청 처리 성공", useReturnTypeSchema = true
    )
    @PostMapping("/password-reset/confirm")
    public ResponseEntity<ApiResponse<Void>> confirmPasswordReset(
            @Valid @RequestBody PasswordResetConfirmRequest request
    ) {
        passwordResetService.confirm(request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }

    @Operation(
            summary = "내 인증 정보 조회",
            description = "Bearer access token의 사용자 클레임을 반환합니다.",
            security = @SecurityRequirement(name = "bearerAuth")
    )
    @GetMapping("/me")
    public ResponseEntity<ApiResponse<AuthenticatedUserResponse>> me(@AuthenticationPrincipal Jwt jwt) {
        User user = currentUserService.requireUser(jwt);
        AuthenticatedUserResponse response = new AuthenticatedUserResponse(
                user.getId(),
                user.getAccountType(),
                user.getEmail(),
                user.getDisplayName(),
                user.getRole().name()
        );

        return ResponseEntity.ok(ApiResponse.success(response));
    }

    private AuthService.JwtTokenPrincipal guestPrincipal(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            return null;
        }
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(authorization.substring("Bearer ".length()));
        } catch (JwtException e) {
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "인증 정보가 올바르지 않습니다.",
                    e
            );
        }
        if (!"GUEST".equals(jwt.getClaimAsString("accountType"))) {
            return null;
        }
        try {
            return new AuthService.JwtTokenPrincipal(
                    Long.valueOf(jwt.getSubject()),
                    AccountType.valueOf(jwt.getClaimAsString("accountType"))
            );
        } catch (RuntimeException e) {
            throw new org.springframework.security.authentication.AuthenticationCredentialsNotFoundException(
                    "인증 정보가 올바르지 않습니다.",
                    e
            );
        }
    }
}
