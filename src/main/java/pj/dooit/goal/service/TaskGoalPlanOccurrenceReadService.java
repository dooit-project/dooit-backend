package pj.dooit.goal.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import pj.dooit.goal.domain.GoalPlanStatus;
import pj.dooit.goal.dto.GoalPlanOccurrenceResponse;
import pj.dooit.goal.dto.GoalPracticeResultResponse;
import pj.dooit.goal.repository.GoalPlanOccurrenceRepository;
import pj.dooit.goal.repository.GoalPracticeResultRepository;
import pj.dooit.task.exception.TaskNotFoundException;
import pj.dooit.task.repository.TaskRepository;
import pj.dooit.user.domain.User;

@Service
@RequiredArgsConstructor
public class TaskGoalPlanOccurrenceReadService {
    private final TaskRepository taskRepository;
    private final GoalPlanOccurrenceRepository occurrenceRepository;
    private final GoalPracticeResultRepository resultRepository;

    @Transactional(readOnly = true)
    public GoalPlanOccurrenceResponse getForOwner(Long taskId, User owner) {
        if (!taskRepository.existsByIdAndOwnerId(taskId, owner.getId())) {
            throw new TaskNotFoundException(taskId);
        }
        // Do not filter by owner in SQL: a corrupt foreign link must not look like an ordinary Task.
        var linked = occurrenceRepository.findAllForTaskRead(taskId);
        if (linked.isEmpty()) return null;
        if (linked.size() != 1) throw new TaskNotFoundException(taskId);
        var occurrence = linked.getFirst();
        if (!owner.getId().equals(occurrence.getOwner().getId())
                || !owner.getId().equals(occurrence.getPlan().getOwner().getId())) {
            throw new TaskNotFoundException(taskId);
        }
        var result = resultRepository.findByOccurrenceId(occurrence.getId())
                .map(GoalPracticeResultResponse::from).orElse(null);
        return GoalPlanOccurrenceResponse.from(occurrence,
                occurrence.getPlan().getStatus() == GoalPlanStatus.ACTIVE, result);
    }
}
