package com.aidashboard.persistence;

import com.aidashboard.domain.Task;
import com.aidashboard.domain.TaskEvent;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for tasks and chronological task events.
 */
public interface TaskStore
{
    /**
     * Lists all tasks belonging to {@code planId} ordered by priority rank ascending then creation time ascending.
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @return unmodifiable list of {@link Task}
     */
    List<Task> findByPlanId( String planId );

    /**
     * Lists all tasks across every plan belonging to {@code projectId}.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link Task}
     */
    List<Task> findByProjectId( String projectId );

    /**
     * Finds a task by its identifier.
     *
     * @param taskId task identifier; must not be {@code null}
     * @return matching task if present
     */
    Optional<Task> findById( String taskId );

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
    List<TaskEvent> findEventsByTaskId( String taskId );

    /**
     * Returns the most recent task events across the dashboard ordered newest first.
     *
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     */
    List<TaskEvent> findRecentEvents( int limit );
}
