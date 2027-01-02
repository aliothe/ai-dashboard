package se.acme.aidashboard.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents an immutable snapshot of a prioritized task within a blueprint.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique UUID-backed task identifier
 * @param blueprintId owning blueprint identifier
 * @param title task summary title
 * @param description detailed task description
 * @param priority priority tier within the blueprint
 * @param status current lifecycle status
 * @param blockedReason reason when {@code status == BLOCKED}, otherwise {@link BlockedReason#NONE}
 * @param progressPercent completion percentage ({@code 0..100})
 * @param coderAgent identifier of the coding agent, or {@code null}
 * @param coderModelId model identifier used by the coding agent, or {@code null}
 * @param reviewerAgent identifier of the reviewing agent, or {@code null}
 * @param reviewerModelId model identifier used by the reviewing agent, or {@code null}
 * @param latestNote most recent progress or review note
 * @param evidence structured work evidence submitted by the coder
 * @param version optimistic concurrency version number
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 * @param completedAt completion timestamp in UTC when terminal, or {@code null}
 * @param claimId active worker claim identifier, or {@code null}
 */
public record Task(
        TaskId id,
        BlueprintId blueprintId,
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
        TaskEvidence evidence,
        int version,
        Instant createdAt,
        Instant updatedAt,
        Instant completedAt,
        @JsonIgnore UUID claimId )
{
    public Task
    {
        Objects.requireNonNull( id, "Task id must not be null" );
        Objects.requireNonNull( blueprintId, "Task blueprintId must not be null" );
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
        evidence = evidence == null ? TaskEvidence.empty() : evidence;
        if( version < 1 )
        {
            throw new DomainValidationException( "version must be >= 1, got: " + version );
        }
        latestNote = latestNote == null ? "" : latestNote;
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        title = title.trim();
    }

    /**
     * Creates a task without an active worker claim.
     */
    public Task(
            final TaskId id,
            final BlueprintId blueprintId,
            final String title,
            final String description,
            final Priority priority,
            final TaskStatus status,
            final BlockedReason blockedReason,
            final int progressPercent,
            final String coderAgent,
            final String coderModelId,
            final String reviewerAgent,
            final String reviewerModelId,
            final String latestNote,
            final TaskEvidence evidence,
            final int version,
            final Instant createdAt,
            final Instant updatedAt,
            final Instant completedAt )
    {
        this( id, blueprintId, title, description, priority, status, blockedReason, progressPercent, coderAgent,
                coderModelId, reviewerAgent, reviewerModelId, latestNote, evidence, version, createdAt, updatedAt,
                completedAt, null );
    }

    /**
     * Convenience constructor creating a task with empty {@link TaskEvidence}.
     */
    public Task(
            final TaskId id,
            final BlueprintId blueprintId,
            final String title,
            final String description,
            final Priority priority,
            final TaskStatus status,
            final BlockedReason blockedReason,
            final int progressPercent,
            final String coderAgent,
            final String coderModelId,
            final String reviewerAgent,
            final String reviewerModelId,
            final String latestNote,
            final int version,
            final Instant createdAt,
            final Instant updatedAt,
            final Instant completedAt )
    {
        this(
                id,
                blueprintId,
                title,
                description,
                priority,
                status,
                blockedReason,
                progressPercent,
                coderAgent,
                coderModelId,
                reviewerAgent,
                reviewerModelId,
                latestNote,
                TaskEvidence.empty(),
                version,
                createdAt,
                updatedAt,
                completedAt );
    }
}
