package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents an immutable audit trail entry recorded when an agent or user acts on a task.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique UUID event identifier
 * @param taskId owning task identifier
 * @param agentId identifier of the agent or human actor
 * @param agentRole role under which the actor performed the action (for example, {@code "CODER"}, {@code "HUMAN"})
 * @param modelId model identifier used by the agent, or {@code null} for human or system actions
 * @param eventType structured event name (for example, {@code "CLAIMED_FOR_CODING"}, {@code "PROGRESS"})
 * @param message descriptive note for this event
 * @param progressPercent optional progress percentage at the time of the event
 * @param metadataJson JSON metadata payload
 * @param createdAt event timestamp in UTC
 */
public record TaskEvent(
        UUID id,
        TaskId taskId,
        String agentId,
        String agentRole,
        String modelId,
        String eventType,
        String message,
        Integer progressPercent,
        String metadataJson,
        Instant createdAt )
{
    public TaskEvent
    {
        Objects.requireNonNull( id, "id must not be null" );
        Objects.requireNonNull( taskId, "taskId must not be null" );
        Objects.requireNonNull( agentId, "agentId must not be null" );
        Objects.requireNonNull( agentRole, "agentRole must not be null" );
        Objects.requireNonNull( eventType, "eventType must not be null" );
        message = message == null ? "" : message;
        if( progressPercent != null && ( progressPercent < 0 || progressPercent > 100 ) )
        {
            throw new DomainValidationException( "progressPercent must be between 0 and 100, got: " + progressPercent );
        }
        metadataJson = ( metadataJson == null || metadataJson.isBlank() ) ? "{}" : metadataJson;
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
    }
}
