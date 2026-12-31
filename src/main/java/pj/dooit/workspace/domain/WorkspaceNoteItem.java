package pj.dooit.workspace.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Index;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.time.LocalDateTime;

@Entity
@Table(name = "`WORKSPACE_NOTE_ITEM`", indexes = @Index(name = "IDX_WORKSPACE_NOTE_ITEM_ORDER", columnList = "NOTE_ID, SORT_ORDER, ID"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class WorkspaceNoteItem {
    public static final int TITLE_MAX_LENGTH = 120;

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "`ID`")
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "`NOTE_ID`", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private WorkspaceNote note;
    @Column(name = "`TITLE`", nullable = false, length = TITLE_MAX_LENGTH)
    private String title;
    @Column(name = "`CHECKED`", nullable = false)
    private boolean checked;
    @Column(name = "`SORT_ORDER`", nullable = false)
    private int sortOrder;
    @Column(name = "`CREATED_AT`", nullable = false)
    private LocalDateTime createdAt;
    @Column(name = "`UPDATED_AT`", nullable = false)
    private LocalDateTime updatedAt;

    WorkspaceNoteItem(WorkspaceNote note, String title, boolean checked, int sortOrder, LocalDateTime time) {
        this.note = note;
        this.title = normalizeTitle(title);
        this.checked = checked;
        this.sortOrder = sortOrder;
        this.createdAt = time;
        this.updatedAt = time;
    }

    static String normalizeTitle(String title) {
        return WorkspaceNote.normalizeTitle(title, TITLE_MAX_LENGTH);
    }

    boolean matches(String title, boolean checked, int sortOrder) {
        return this.title.equals(title) && this.checked == checked && this.sortOrder == sortOrder;
    }

    void replace(String title, boolean checked, int sortOrder, LocalDateTime time) {
        if (!matches(title, checked, sortOrder)) {
            this.title = title;
            this.checked = checked;
            this.sortOrder = sortOrder;
            this.updatedAt = time;
        }
    }
}
