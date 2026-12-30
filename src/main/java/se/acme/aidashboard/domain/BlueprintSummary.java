package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Summarizes a blueprint with its active priority tier, task progress, attention indicators, and team override state.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param blueprint blueprint metadata
 * @param activePriorityTier label of the highest priority tier with incomplete tasks, or {@code null} if complete
 * @param totalTasks total number of tasks in this blueprint
 * @param completedTasks number of tasks in terminal states ({@code DONE} or {@code CANCELLED})
 * @param completionPercent overall completion percentage ({@code 0..100})
 * @param awaitingUserInputCount number of tasks blocked with {@link BlockedReason#AWAITING_USER_INPUT}
 * @param needsHumanCount total count of items requiring human attention on this blueprint
 * @param blueprintOverrideApplied {@code true} if any role has a blueprint-level team override
 */
public record BlueprintSummary(
        Blueprint blueprint,
        String activePriorityTier,
        int totalTasks,
        int completedTasks,
        int completionPercent,
        int awaitingUserInputCount,
        int needsHumanCount,
        boolean blueprintOverrideApplied )
{
    public BlueprintSummary
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        totalTasks = Math.max( 0, totalTasks );
        completedTasks = Math.max( 0, completedTasks );
        completionPercent = Math.max( 0, Math.min( 100, completionPercent ) );
        awaitingUserInputCount = Math.max( 0, awaitingUserInputCount );
        needsHumanCount = Math.max( 0, needsHumanCount );
    }
}
