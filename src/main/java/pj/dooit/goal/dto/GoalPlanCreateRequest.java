package pj.dooit.goal.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record GoalPlanCreateRequest(
        Long goalId,

        @NotBlank
        @Size(max = 120)
        String name,

        @Size(max = 200)
        String triggerText,

        @NotNull
        @Valid
        GoalPlanScheduleRequest schedule,

        @NotNull
        @Valid
        GoalPlanActionRequest standardAction,

        @Schema(nullable = true, description = "생략 또는 null이면 최소 실천 미설정. 전체 내용 수정 시 기존 값도 제거됩니다.")
        @Valid
        GoalPlanActionRequest minimumAction,

        @Size(max = 300)
        String nextAction
) {
    public GoalPlanCreateRequest withGoalId(Long goalId) {
        return new GoalPlanCreateRequest(
                goalId,
                name,
                triggerText,
                schedule,
                standardAction,
                minimumAction,
                nextAction
        );
    }
}
