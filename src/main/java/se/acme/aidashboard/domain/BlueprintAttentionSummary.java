package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Aggregated human-attention indicators for a blueprint.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable collections.</p>
 *
 * @param needsHumanCount total count of items requiring human attention
 * @param awaitingBlueprintApproval {@code true} when the blueprint is in {@link BlueprintStatus#DRAFT}
 * @param awaitingUserInputTaskIds task IDs currently in {@code BLOCKED (AWAITING_USER_INPUT)}
 * @param manualBlockedTaskIds task IDs currently in {@code BLOCKED (MANUAL)}
 * @param staleTaskIds active task IDs with no updates for at least the configured stale threshold
 * @param reviewLoopTaskIds non-terminal task IDs rejected in review two or more times
 * @param taskHealth per-task health indicators keyed by task ID
 */
public record BlueprintAttentionSummary(
        int needsHumanCount,
        boolean awaitingBlueprintApproval,
        List<TaskId> awaitingUserInputTaskIds,
        List<TaskId> manualBlockedTaskIds,
        List<TaskId> staleTaskIds,
        List<TaskId> reviewLoopTaskIds,
        Map<TaskId, TaskHealth> taskHealth )
{
    private static final BlueprintAttentionSummary EMPTY = new BlueprintAttentionSummary(
            0, false, List.of(), List.of(), List.of(), List.of(), Map.of() );

    public BlueprintAttentionSummary
    {
        awaitingUserInputTaskIds = List.copyOf(
                Objects.requireNonNull( awaitingUserInputTaskIds, "awaitingUserInputTaskIds must not be null" ) );
        manualBlockedTaskIds = List.copyOf( Objects.requireNonNull( manualBlockedTaskIds, "manualBlockedTaskIds must not be null" ) );
        staleTaskIds = List.copyOf( Objects.requireNonNull( staleTaskIds, "staleTaskIds must not be null" ) );
        reviewLoopTaskIds = List.copyOf( Objects.requireNonNull( reviewLoopTaskIds, "reviewLoopTaskIds must not be null" ) );
        taskHealth = Map.copyOf( Objects.requireNonNull( taskHealth, "taskHealth must not be null" ) );
    }

    /**
     * Returns an empty {@link BlueprintAttentionSummary} with zero alerts.
     *
     * @return empty summary
     */
    public static BlueprintAttentionSummary empty()
    {
        return EMPTY;
    }
}
