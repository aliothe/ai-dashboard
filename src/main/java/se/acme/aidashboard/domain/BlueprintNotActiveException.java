package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Indicates that an agent attempted to claim, start, progress, or review a task while the owning blueprint is not
 * in {@link BlueprintStatus#ACTIVE} state (for example, {@link BlueprintStatus#DRAFT} or {@link BlueprintStatus#PAUSED}).
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class BlueprintNotActiveException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final transient BlueprintId blueprintId;
    private final BlueprintStatus currentStatus;

    /**
     * Creates a new exception explaining why execution is gated by the blueprint's lifecycle state.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param currentStatus current non-active blueprint status; must not be {@code null}
     */
    public BlueprintNotActiveException( final BlueprintId blueprintId, final BlueprintStatus currentStatus )
    {
        super( buildMessage( blueprintId, currentStatus ) );
        this.blueprintId = Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        this.currentStatus = Objects.requireNonNull( currentStatus, "currentStatus must not be null" );
    }

    private static String buildMessage( final BlueprintId blueprintId, final BlueprintStatus status )
    {
        return switch( status )
        {
            case DRAFT -> "Blueprint " + blueprintId + " is currently in DRAFT status awaiting human approval before Coders or Reviewers may execute tasks.";
            case PAUSED -> "Blueprint " + blueprintId + " is currently PAUSED by the user. Wait until the blueprint is resumed.";
            case COMPLETED -> "Blueprint " + blueprintId + " is COMPLETED and no longer accepts active task execution.";
            case ARCHIVED -> "Blueprint " + blueprintId + " is ARCHIVED and read-only.";
            case ACTIVE -> "Blueprint " + blueprintId + " is not active.";
        };
    }

    /**
     * Returns the blueprint identifier.
     *
     * @return blueprint ID
     */
    public BlueprintId blueprintId()
    {
        return blueprintId;
    }

    /**
     * Returns the current lifecycle status of the blueprint.
     *
     * @return current {@link BlueprintStatus}
     */
    public BlueprintStatus currentStatus()
    {
        return currentStatus;
    }
}
