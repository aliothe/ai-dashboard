package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskId;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for tasks and chronological task events.
 */
public interface TaskStore
{
    /**
     * Lists all tasks belonging to {@code blueprintId} ordered by priority rank ascending then creation time ascending.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return unmodifiable list of {@link Task}
     */
    List<Task> findByBlueprintId( BlueprintId blueprintId );

    /**
     * Lists all tasks across every blueprint belonging to {@code projectId}.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link Task}
     */
    List<Task> findByProjectId( ProjectId projectId );

    /**
     * Finds a task by its identifier.
     *
     * @param taskId task identifier; must not be {@code null}
     * @return matching task if present
     */
    Optional<Task> findById( TaskId taskId );

    /**
     * Inserts a new task.
     *
     * @param task task to insert; must not be {@code null}
     */
    void insert( Task task );

    /**
     * Updates an existing task using optimistic concurrency on {@code expectedVersion}.
     *
     * @param task updated task containing the new incremented version; must not be {@code null}
     * @param expectedVersion version expected in the database row before updating
     * @return {@code true} if the row matched {@code expectedVersion} and was updated
     */
    boolean update( Task task, int expectedVersion );

    /**
     * Appends an immutable audit event for a task.
     *
     * @param event event to persist; must not be {@code null}
     */
    void insertEvent( TaskEvent event );

    /**
     * Lists all events for {@code taskId} ordered chronologically ascending.
     *
     * @param taskId task identifier; must not be {@code null}
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findEventsByTaskId( TaskId taskId );

    /**
     * Lists all task events across every task belonging to {@code blueprintId} ordered chronologically ascending.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findEventsByBlueprintId( BlueprintId blueprintId );

    /**
     * Lists all task events across every blueprint belonging to {@code projectId} ordered chronologically ascending.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findEventsByProjectId( ProjectId projectId );

    /**
     * Returns the most recent task events across the dashboard ordered newest first.
     *
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findRecentEvents( int limit );

    /**
     * Returns the most recent task events belonging to {@code projectId} ordered newest first.
     *
     * @param projectId project identifier; must not be {@code null}
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findRecentEventsByProjectId( ProjectId projectId, int limit );

    /**
     * Returns the most recent task events belonging to {@code blueprintId} ordered newest first.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findRecentEventsByBlueprintId( BlueprintId blueprintId, int limit );
}
