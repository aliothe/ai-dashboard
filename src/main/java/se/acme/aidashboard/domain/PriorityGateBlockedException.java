package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Indicates that work on a lower-priority task is blocked until higher-priority tasks in the same blueprint finish.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class PriorityGateBlockedException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final transient BlueprintId blueprintId;
    private final transient TaskId requestedTaskId;
    private final transient Priority requestedPriority;
    private final transient Priority activePriority;
    private final transient List<BlockingTaskSummary> blockingTasks;

    /**
     * Creates a priority-gate violation detailing the active tier and blocking tasks.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param requestedTaskId task identifier that was blocked; must not be {@code null}
     * @param requestedPriority priority of the blocked task; must not be {@code null}
     * @param activePriority highest non-terminal priority currently open; must not be {@code null}
     * @param blockingTasks non-empty list of blocking higher-priority tasks; must not be {@code null}
     */
    public PriorityGateBlockedException(
            final BlueprintId blueprintId,
            final TaskId requestedTaskId,
            final Priority requestedPriority,
            final Priority activePriority,
            final List<BlockingTaskSummary> blockingTasks )
    {
        super( buildMessage( requestedPriority, activePriority, blockingTasks ) );
        this.blueprintId = Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        this.requestedTaskId = Objects.requireNonNull( requestedTaskId, "requestedTaskId must not be null" );
        this.requestedPriority = Objects.requireNonNull( requestedPriority, "requestedPriority must not be null" );
        this.activePriority = Objects.requireNonNull( activePriority, "activePriority must not be null" );
        this.blockingTasks = List.copyOf( Objects.requireNonNull( blockingTasks, "blockingTasks must not be null" ) );
    }

    private static String buildMessage(
            final Priority requested,
            final Priority active,
            final List<BlockingTaskSummary> blockers )
    {
        final String summary = blockers.stream()
                .map( b -> b.id() + " [" + b.priority() + " " + b.status() + ": " + b.title() + "]" )
                .collect( Collectors.joining( ", " ) );
        return "Priority gate blocked: cannot work on tier " + requested.label()
                + " while higher-priority tier " + active.label()
                + " has incomplete tasks: " + summary;
    }

    /**
     * Returns the blueprint identifier.
     *
     * @return the blueprint ID
     */
    public BlueprintId blueprintId()
    {
        return blueprintId;
    }

    /**
     * Returns the task identifier whose transition was rejected.
     *
     * @return the requested task ID
     */
    public TaskId requestedTaskId()
    {
        return requestedTaskId;
    }

    /**
     * Returns the priority of the blocked task.
     *
     * @return the requested {@link Priority}
     */
    public Priority requestedPriority()
    {
        return requestedPriority;
    }

    /**
     * Returns the highest non-terminal priority currently active on the blueprint.
     *
     * @return the active {@link Priority}
     */
    public Priority activePriority()
    {
        return activePriority;
    }

    /**
     * Returns an unmodifiable list of higher-priority tasks blocking progress.
     *
     * @return unmodifiable list of {@link BlockingTaskSummary}
     */
    public List<BlockingTaskSummary> blockingTasks()
    {
        return blockingTasks;
    }
}
