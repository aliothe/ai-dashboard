package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Summarizes a higher-priority non-terminal task that blocks work in lower priority tiers.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id task identifier
 * @param title task title
 * @param priority priority label (for example, {@code "P0"})
 * @param status current non-terminal status
 * @param coderAgent currently assigned coder agent, or {@code null}
 * @param reviewerAgent currently assigned reviewer agent, or {@code null}
 */
public record BlockingTaskSummary(
        TaskId id,
        String title,
        String priority,
        TaskStatus status,
        String coderAgent,
        String reviewerAgent )
{
    public BlockingTaskSummary
    {
        Objects.requireNonNull( id, "id must not be null" );
        Objects.requireNonNull( title, "title must not be null" );
        Objects.requireNonNull( priority, "priority must not be null" );
        Objects.requireNonNull( status, "status must not be null" );
    }

    /**
     * Builds a blocking summary from a full {@link Task}.
     *
     * @param task non-terminal blocking task; must not be {@code null}
     * @return immutable {@link BlockingTaskSummary}
     */
    public static BlockingTaskSummary fromTask( final Task task )
    {
        Objects.requireNonNull( task, "task must not be null" );
        return new BlockingTaskSummary(
                task.id(),
                task.title(),
                task.priority().label(),
                task.status(),
                task.coderAgent(),
                task.reviewerAgent() );
    }
}
