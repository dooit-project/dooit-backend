package pj.dooit.task.domain;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;
import pj.dooit.user.domain.User;

@Entity
@Table(name = "`TASK_IMAGE_RECEIPT`", uniqueConstraints = {
        @UniqueConstraint(name = "UK_TASK_IMAGE_OWNER_KEY", columnNames = {"`OWNER_USER_ID`", "`KEY_HASH`"}),
        @UniqueConstraint(name = "UK_TASK_IMAGE_RECEIPT_TASK", columnNames = "`TASK_ID`")
})
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class TaskImageReceipt {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "`ID`")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "`OWNER_USER_ID`", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private User owner;

    @Column(name = "`KEY_HASH`", nullable = false, length = 64)
    private String keyHash;

    @Getter
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "`TASK_ID`")
    @OnDelete(action = OnDeleteAction.SET_NULL)
    private Task task;

    public TaskImageReceipt(User owner, String keyHash, Task task) {
        this.owner = owner;
        this.keyHash = keyHash;
        this.task = task;
    }
}
