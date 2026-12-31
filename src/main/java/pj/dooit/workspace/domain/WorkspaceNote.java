package pj.dooit.workspace.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Index;
import jakarta.persistence.CascadeType;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import pj.dooit.Constant;
import pj.dooit.workspace.exception.WorkspaceNoteConflictException;
import pj.dooit.workspace.exception.WorkspaceNoteItemNotFoundException;
import pj.dooit.workspace.exception.WorkspaceValidationException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Entity
@Table(name = "`WORKSPACE_NOTE`", indexes = @Index(name = "IDX_WORKSPACE_NOTE_WORKSPACE_CREATED", columnList = "WORKSPACE_ID, CREATED_AT, ID"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceNote {
    public static final int TITLE_MAX_LENGTH = 100;
    public static final int BODY_MAX_LENGTH = 4000;
    public static final int MAX_ITEMS = 100;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "`ID`")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "`WORKSPACE_ID`", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private SharedWorkspace workspace;

    @Column(name = "`TITLE`", nullable = false, length = TITLE_MAX_LENGTH)
    private String title;
    @Column(name = "`BODY`", columnDefinition = "TEXT")
    private String body;
    @Column(name = "`VERSION`", nullable = false)
    private long version = 1;
    @Column(name = "`CREATED_AT`", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "`UPDATED_AT`", nullable = false)
    private LocalDateTime updatedAt;

    @OneToMany(mappedBy = "note", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("sortOrder ASC, id ASC")
    private List<WorkspaceNoteItem> items = new ArrayList<>();

    public WorkspaceNote(SharedWorkspace workspace, String title, String body, List<String> itemTitles) {
        this.workspace = Objects.requireNonNull(workspace);
        this.title = normalizeTitle(title, TITLE_MAX_LENGTH);
        this.body = normalizeBody(body);
        if (itemTitles == null || itemTitles.size() > MAX_ITEMS) {
            throw new WorkspaceValidationException("노트 항목은 100개 이하여야 합니다.");
        }
        List<String> normalized = itemTitles.stream().map(WorkspaceNoteItem::normalizeTitle).toList();
        this.createdAt = now();
        this.updatedAt = createdAt;
        for (String itemTitle : normalized) {
            items.add(new WorkspaceNoteItem(this, itemTitle, false, items.size(), createdAt));
        }
    }

    public List<WorkspaceNoteItem> getItems() {
        return Collections.unmodifiableList(items);
    }

    public void requireVersion(Long expectedVersion) {
        if (expectedVersion == null || expectedVersion <= 0) {
            throw new WorkspaceValidationException("expectedVersion은 양수여야 합니다.");
        }
        if (version != expectedVersion) {
            throw new WorkspaceNoteConflictException();
        }
    }

    public void replace(String title, String body, List<ReplacementItem> replacements) {
        String normalizedTitle = normalizeTitle(title, TITLE_MAX_LENGTH);
        String normalizedBody = normalizeBody(body);
        if (replacements == null || replacements.size() > MAX_ITEMS) {
            throw new WorkspaceValidationException("노트 항목 배열은 필수이며 100개 이하여야 합니다.");
        }
        Map<Long, WorkspaceNoteItem> existing = new HashMap<>();
        items.forEach(item -> existing.put(item.getId(), item));
        Set<Long> ids = new HashSet<>();
        List<ReplacementItem> normalized = new ArrayList<>();
        for (ReplacementItem item : replacements) {
            if (item == null || item.checked() == null || (item.id() != null && item.id() <= 0)) {
                throw new WorkspaceValidationException("항목 값이 올바르지 않습니다.");
            }
            String itemTitle = WorkspaceNoteItem.normalizeTitle(item.title());
            if (item.id() != null && !ids.add(item.id())) {
                throw new WorkspaceValidationException("항목 ID는 중복될 수 없습니다.");
            }
            normalized.add(new ReplacementItem(item.id(), itemTitle, item.checked()));
        }
        for (Long itemId : ids) {
            if (!existing.containsKey(itemId)) {
                throw new WorkspaceNoteItemNotFoundException(itemId);
            }
        }
        boolean changed = !this.title.equals(normalizedTitle) || !Objects.equals(this.body, normalizedBody)
                || items.size() != normalized.size();
        for (int i = 0; i < normalized.size(); i++) {
            ReplacementItem value = normalized.get(i);
            WorkspaceNoteItem item = existing.get(value.id());
            changed |= item == null || !item.matches(value.title(), value.checked(), i);
        }
        if (!changed) {
            return;
        }
        advanceVersion();
        this.title = normalizedTitle;
        this.body = normalizedBody;
        List<WorkspaceNoteItem> ordered = new ArrayList<>();
        for (int i = 0; i < normalized.size(); i++) {
            ReplacementItem value = normalized.get(i);
            WorkspaceNoteItem item = existing.get(value.id());
            if (item == null) {
                item = new WorkspaceNoteItem(this, value.title(), value.checked(), i, updatedAt);
            } else {
                item.replace(value.title(), value.checked(), i, updatedAt);
            }
            ordered.add(item);
        }
        items.clear();
        items.addAll(ordered);
    }

    public void setChecked(Long itemId, Boolean checked) {
        if (checked == null) {
            throw new WorkspaceValidationException("checked는 필수입니다.");
        }
        WorkspaceNoteItem item = items.stream().filter(value -> value.getId().equals(itemId)).findFirst()
                .orElseThrow(() -> new WorkspaceNoteItemNotFoundException(itemId));
        if (item.isChecked() == checked) {
            return;
        }
        advanceVersion();
        item.replace(item.getTitle(), checked, item.getSortOrder(), updatedAt);
    }

    private void advanceVersion() {
        if (version == Long.MAX_VALUE) {
            throw new WorkspaceNoteConflictException();
        }
        version++;
        updatedAt = now();
    }

    static String normalizeTitle(String value, int limit) {
        if (value == null || value.length() > limit || value.trim().isBlank()) {
            throw new WorkspaceValidationException("노트 제목 길이가 올바르지 않습니다.");
        }
        return value.trim();
    }

    private static String normalizeBody(String body) {
        if (body != null && body.length() > BODY_MAX_LENGTH) {
            throw new WorkspaceValidationException("노트 본문은 4000자 이하여야 합니다.");
        }
        return body == null || body.isBlank() ? null : body;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(Constant.ZONE).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    }

    public record ReplacementItem(Long id, String title, Boolean checked) {}
}
