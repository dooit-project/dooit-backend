package pj.dooit.goal.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import pj.dooit.goal.domain.GoalPlan;
import pj.dooit.goal.domain.GoalPlanStatus;
import pj.dooit.goal.domain.GoalPlanVersion;

import java.time.LocalDateTime;

public record GoalPlanResponse(
        Long id,
        Long goalId,
        GoalPlanStatus status,
        int currentVersion,
        String name,
        String triggerText,
        GoalPlanScheduleResponse schedule,
        GoalPlanActionResponse standardAction,
        @Schema(nullable = true, description = "최소 실천 미설정이면 null")
        GoalPlanActionResponse minimumAction,
        String nextAction,
        LocalDateTime archivedAt,
        LocalDateTime createdAt,
        LocalDateTime updatedAt
) {
    public static GoalPlanResponse from(GoalPlan plan, GoalPlanVersion version) {
        return new GoalPlanResponse(
                plan.getId(),
                plan.getGoal() == null ? null : plan.getGoal().getId(),
                plan.getStatus(),
                plan.getCurrentVersion(),
                version.getName(),
                version.getTriggerText(),
                GoalPlanScheduleResponse.from(version),
                new GoalPlanActionResponse(
                        version.getStandardActionText(),
                        version.getStandardTargetAmount(),
                        version.getStandardEstimatedMinutes()
                ),
                version.getMinimumActionText() == null ? null : new GoalPlanActionResponse(
                        version.getMinimumActionText(),
                        version.getMinimumTargetAmount(),
                        version.getMinimumEstimatedMinutes()
                ),
                version.getNextAction(),
                plan.getArchivedAt(),
                plan.getCreatedAt(),
                plan.getUpdatedAt()
        );
    }
}
