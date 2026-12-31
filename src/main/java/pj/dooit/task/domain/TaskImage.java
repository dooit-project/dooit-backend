package pj.dooit.task.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

@Entity
@Table(name = "`TASK_IMAGE`")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskImage {
    @Id
    @Column(name = "`TASK_ID`")
    private Long taskId;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "`TASK_ID`")
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Task task;

    @Column(name = "`MEDIA_TYPE`", nullable = false, length = 10)
    private String mediaType;

    @Lob
    @Column(name = "`CONTENT`", nullable = false, length = 4194304)
    private byte[] content;

    @Column(name = "`REQUEST_HASH`", nullable = false, length = 64)
    private String requestHash;

    public TaskImage(Task task, String mediaType, byte[] content, String requestHash) {
        this.task = task;
        this.mediaType = mediaType;
        this.content = content;
        this.requestHash = requestHash;
    }
}
