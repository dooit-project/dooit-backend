package pj.dooit.workspace.controller;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import pj.dooit.auth.service.CurrentUserService;
import pj.dooit.user.domain.User;
import pj.dooit.common.api.ApiResponse;
import pj.dooit.workspace.dto.WorkspaceNoteCreateRequest;
import pj.dooit.workspace.dto.WorkspaceNoteReplaceRequest;
import pj.dooit.workspace.dto.WorkspaceNoteCheckedRequest;
import pj.dooit.workspace.dto.WorkspaceNoteResponse;
import pj.dooit.workspace.exception.WorkspaceValidationException;
import pj.dooit.workspace.service.WorkspaceNoteService;

import java.util.List;

@RestController
@RequestMapping("/api/v1/workspaces/{workspaceId}/notes")
@RequiredArgsConstructor
public class WorkspaceNoteV1Controller {
    private final CurrentUserService currentUserService;
    private final WorkspaceNoteService noteService;

    @ModelAttribute
    public void preventCaching(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
    }

    @PostMapping
    public ResponseEntity<ApiResponse<WorkspaceNoteResponse>> create(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId, @Valid @RequestBody WorkspaceNoteCreateRequest request) {
        User user = currentUserService.requireUser(jwt);
        return ResponseEntity.status(201).body(ApiResponse.success(noteService.create(workspaceId, request, user)));
    }

    @GetMapping
    public ResponseEntity<ApiResponse<List<WorkspaceNoteResponse>>> list(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId) {
        User user = currentUserService.requireUser(jwt);
        return ResponseEntity.ok(ApiResponse.success(noteService.findAll(workspaceId, user)));
    }

    @GetMapping("/{noteId}")
    public ResponseEntity<ApiResponse<WorkspaceNoteResponse>> get(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId, @PathVariable Long noteId) {
        User user = currentUserService.requireUser(jwt);
        return ResponseEntity.ok(ApiResponse.success(noteService.get(workspaceId, noteId, user)));
    }

    @PutMapping("/{noteId}")
    public ResponseEntity<ApiResponse<WorkspaceNoteResponse>> replace(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId, @PathVariable Long noteId, @Valid @RequestBody WorkspaceNoteReplaceRequest request) {
        User user = currentUserService.requireUser(jwt);
        return ResponseEntity.ok(ApiResponse.success(noteService.replace(workspaceId, noteId, request, user)));
    }

    @PatchMapping("/{noteId}/items/{itemId}/checked")
    public ResponseEntity<ApiResponse<WorkspaceNoteResponse>> checked(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId, @PathVariable Long noteId, @PathVariable Long itemId,
            @Valid @RequestBody WorkspaceNoteCheckedRequest request) {
        User user = currentUserService.requireUser(jwt);
        return ResponseEntity.ok(ApiResponse.success(noteService.setChecked(workspaceId, noteId, itemId, request, user)));
    }

    @DeleteMapping("/{noteId}")
    public ResponseEntity<ApiResponse<Void>> delete(@AuthenticationPrincipal Jwt jwt,
            @PathVariable Long workspaceId, @PathVariable Long noteId, @RequestParam String expectedVersion) {
        User user = currentUserService.requireUser(jwt);
        Long version;
        try {
            version = Long.valueOf(expectedVersion);
            if (version <= 0) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            throw new WorkspaceValidationException("expectedVersion은 Long 범위의 양수여야 합니다.");
        }
        noteService.delete(workspaceId, noteId, version, user);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
