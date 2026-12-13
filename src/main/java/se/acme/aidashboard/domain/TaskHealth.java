package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Computed observability health indicators and server-tracked execution durations for an individual task.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param taskId task identifier
 * @param reviewCycles number of {@code CHANGES_REQUESTED} verdicts recorded on this task
 * @param reviewLoop {@code true} when a non-terminal task has bounced through review two or more times
 * @param stale {@code true} when an active claimed task has had no updates for at least the stale threshold
 * @param idleSeconds seconds elapsed since {@code task.updatedAt()}
 * @param codingSeconds cumulative active coding seconds across coding claims (excluding preempted or blocked intervals)
 * @param reviewSeconds cumulative active review seconds across review cycles
 * @param totalWorkSeconds sum of {@code codingSeconds} and {@code reviewSeconds}
 * @param leadTimeSeconds wall-clock seconds from task creation to completion (or current time when open)
 */
public record TaskHealth(
        TaskId taskId,
        int reviewCycles,
        boolean reviewLoop,
        boolean stale,
        long idleSeconds,
        long codingSeconds,
        long reviewSeconds,
        long totalWorkSeconds,
        long leadTimeSeconds )
{
    public TaskHealth
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        idleSeconds = Math.max( 0L, idleSeconds );
        codingSeconds = Math.max( 0L, codingSeconds );
        reviewSeconds = Math.max( 0L, reviewSeconds );
        totalWorkSeconds = Math.max( 0L, totalWorkSeconds );
        leadTimeSeconds = Math.max( 0L, leadTimeSeconds );
    }
}
