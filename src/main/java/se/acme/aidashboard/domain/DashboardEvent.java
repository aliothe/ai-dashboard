package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Immutable event broadcast to connected local browsers over Server-Sent Events after a transaction commits.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param type event topic name (for example, {@code "task.progress"}, {@code "tier.unlocked"})
 * @param projectId related project identifier, or {@code null} for global model catalog updates
 * @param blueprintId related blueprint identifier, or {@code null}
 * @param taskId related task identifier, or {@code null}
 * @param summary human-readable summary for the live activity feed
 * @param timestamp UTC timestamp when the event was created
 */
public record DashboardEvent(
        String type,
        ProjectId projectId,
        BlueprintId blueprintId,
        TaskId taskId,
        String summary,
        Instant timestamp )
{
    public DashboardEvent
    {
        Objects.requireNonNull( type, "type must not be null" );
        summary = summary == null ? "" : summary;
        Objects.requireNonNull( timestamp, "timestamp must not be null" );
    }

    /**
     * Creates a new {@link DashboardEvent}.
     *
     * @param type event topic name
     * @param projectId project identifier, or {@code null}
     * @param blueprintId blueprint identifier, or {@code null}
     * @param taskId task identifier, or {@code null}
     * @param summary human-readable event message
     * @param timestamp event timestamp
     * @return immutable {@link DashboardEvent}
     */
    public static DashboardEvent of(
            final String type,
            final ProjectId projectId,
            final BlueprintId blueprintId,
            final TaskId taskId,
            final String summary,
            final Instant timestamp )
    {
        return new DashboardEvent( type, projectId, blueprintId, taskId, summary, timestamp );
    }
}
