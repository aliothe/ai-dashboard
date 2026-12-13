package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Read-only view of a single priority tier lane within a {@link BlueprintSnapshot}.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable lists.</p>
 *
 * @param rank zero-based priority rank
 * @param label display label (for example, {@code "P0"})
 * @param locked {@code true} when higher-priority non-terminal tasks prevent starting or approving work in this tier
 * @param active {@code true} when this tier is the currently active priority gate
 * @param lockedByPriority label of the highest incomplete tier blocking this lane, or {@code null} when unlocked
 * @param blockingTasks higher-priority non-terminal tasks blocking this tier (empty when unlocked)
 * @param tasks tasks assigned to this priority tier ordered by creation time
 */
public record PriorityTierView(
        int rank,
        String label,
        boolean locked,
        boolean active,
        String lockedByPriority,
        List<BlockingTaskSummary> blockingTasks,
        List<Task> tasks )
{
    public PriorityTierView
    {
        Objects.requireNonNull( label, "label must not be null" );
        blockingTasks = List.copyOf( Objects.requireNonNull( blockingTasks, "blockingTasks must not be null" ) );
        tasks = List.copyOf( Objects.requireNonNull( tasks, "tasks must not be null" ) );
    }
}
