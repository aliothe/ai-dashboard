package com.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents an immutable snapshot of a prioritized task within an overview plan.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique task identifier
 * @param planId owning overview plan identifier
 * @param title task summary title
 * @param description detailed task description
 * @param priority priority tier within the plan
 * @param status current lifecycle status
 * @param blockedReason reason when {@code status == BLOCKED}, otherwise {@link BlockedReason#NONE}
 * @param progressPercent completion percentage ({@code 0..100})
 * @param coderAgent identifier of the coding agent, or {@code null}
 * @param coderModelId model identifier used by the coding agent, or {@code null}
 * @param reviewerAgent identifier of the reviewing agent, or {@code null}
 * @param reviewerModelId model identifier used by the reviewing agent, or {@code null}
 * @param latestNote most recent progress or review note
 * @param version optimistic concurrency version number
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 * @param completedAt completion timestamp in UTC when terminal, or {@code null}
 */
public record Task(
        String id,
        String planId,
        String title,
        String description,
        Priority priority,
        TaskStatus status,
        BlockedReason blockedReason,
        int progressPercent,
        String coderAgent,
        String coderModelId,
        String reviewerAgent,
        String reviewerModelId,
        String latestNote,
        int version,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt )
{
    public Task
    {
        if( id == null || id.isBlank() )
        {
            throw new DomainValidationException( "Task id must not be blank" );
        }
        if( planId == null || planId.isBlank() )
        {
            throw new DomainValidationException( "Task planId must not be blank" );
        }
        if( title == null || title.isBlank() )
        {
            throw new DomainValidationException( "Task title must not be blank" );
        }
        description = description == null ? "" : description;
        Objects.requireNonNull( priority, "priority must not be null" );
        Objects.requireNonNull( status, "status must not be null" );
        Objects.requireNonNull( blockedReason, "blockedReason must not be null" );
        if( progressPercent < 0 || progressPercent > 100 )
        {
            throw new DomainValidationException( "progressPercent must be between 0 and 100, got: " + progressPercent );
        }
        if( version < 1 )
        {
            throw new DomainValidationException( "version must be >= 1, got: " + version );
        }
        latestNote = latestNote == null ? "" : latestNote;
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        id = id.trim();
        planId = planId.trim();
        title = title.trim();
    }
}
