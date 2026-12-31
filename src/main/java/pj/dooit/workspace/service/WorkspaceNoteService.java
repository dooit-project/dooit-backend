package pj.dooit.workspace.service;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pj.dooit.user.domain.User;
import pj.dooit.workspace.domain.SharedWorkspace;
import pj.dooit.workspace.domain.WorkspaceNote;
import pj.dooit.workspace.dto.WorkspaceNoteCreateRequest;
import pj.dooit.workspace.dto.WorkspaceNoteReplaceRequest;
import pj.dooit.workspace.dto.WorkspaceNoteCheckedRequest;
import pj.dooit.workspace.dto.WorkspaceNoteResponse;
import pj.dooit.workspace.exception.WorkspaceNoteConflictException;
import pj.dooit.workspace.exception.WorkspaceNoteNotFoundException;
import pj.dooit.workspace.exception.WorkspaceValidationException;
import pj.dooit.workspace.repository.WorkspaceNoteRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class WorkspaceNoteService {
    private final WorkspaceService workspaceService;
    private final WorkspaceNoteRepository noteRepository;

    @Transactional(readOnly = true)
    public List<WorkspaceNoteResponse> findAll(Long workspaceId, User user) {
        workspaceService.requireReadableWorkspace(workspaceId, user);
        return noteRepository.findAllWithItems(workspaceId).stream().map(WorkspaceNoteResponse::from).toList();
    }

    @Transactional(readOnly = true)
    public WorkspaceNoteResponse get(Long workspaceId, Long noteId, User user) {
        workspaceService.requireReadableWorkspace(workspaceId, user);
        return WorkspaceNoteResponse.from(findNote(workspaceId, noteId));
    }

    @Transactional
    public WorkspaceNoteResponse create(Long workspaceId, WorkspaceNoteCreateRequest request, User user) {
        try {
            SharedWorkspace workspace = workspaceService.requireEditableWorkspaceForUpdate(workspaceId, user);
            List<String> titles = request.items() == null ? List.of() : request.items().stream().map(item -> {
                if (item == null) {
                    throw new WorkspaceValidationException("항목은 null일 수 없습니다.");
                }
                return item.title();
            }).toList();
            WorkspaceNote note = new WorkspaceNote(workspace, request.title(), request.body(), titles);
            return WorkspaceNoteResponse.from(noteRepository.saveAndFlush(note));
        } catch (PessimisticLockingFailureException e) {
            throw new WorkspaceNoteConflictException();
        }
    }

    @Transactional
    public WorkspaceNoteResponse replace(Long workspaceId, Long noteId, WorkspaceNoteReplaceRequest request, User user) {
        try {
            workspaceService.requireEditableWorkspaceForUpdate(workspaceId, user);
            WorkspaceNote note = findNote(workspaceId, noteId);
            note.requireVersion(request.expectedVersion());
            List<WorkspaceNote.ReplacementItem> items = request.items() == null ? null : request.items().stream()
                    .map(item -> item == null ? null : new WorkspaceNote.ReplacementItem(item.id(), item.title(), item.checked())).toList();
            note.replace(request.title(), request.body(), items);
            noteRepository.flush();
            return WorkspaceNoteResponse.from(note);
        } catch (PessimisticLockingFailureException e) {
            throw new WorkspaceNoteConflictException();
        }
    }

    @Transactional
    public WorkspaceNoteResponse setChecked(Long workspaceId, Long noteId, Long itemId, WorkspaceNoteCheckedRequest request, User user) {
        try {
            workspaceService.requireEditableWorkspaceForUpdate(workspaceId, user);
            WorkspaceNote note = findNote(workspaceId, noteId);
            note.requireVersion(request.expectedVersion());
            note.setChecked(itemId, request.checked());
            noteRepository.flush();
            return WorkspaceNoteResponse.from(note);
        } catch (PessimisticLockingFailureException e) {
            throw new WorkspaceNoteConflictException();
        }
    }

    @Transactional
    public void delete(Long workspaceId, Long noteId, Long expectedVersion, User user) {
        try {
            workspaceService.requireEditableWorkspaceForUpdate(workspaceId, user);
            WorkspaceNote note = findNote(workspaceId, noteId);
            note.requireVersion(expectedVersion);
            noteRepository.delete(note);
            noteRepository.flush();
        } catch (PessimisticLockingFailureException e) {
            throw new WorkspaceNoteConflictException();
        }
    }

    private WorkspaceNote findNote(Long workspaceId, Long noteId) {
        return noteRepository.findWithItems(workspaceId, noteId).orElseThrow(() -> new WorkspaceNoteNotFoundException(noteId));
    }
}
