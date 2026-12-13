package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Represents a persisted assignment of a model to a role on either a project or a blueprint.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique UUID assignment identifier
 * @param scopeType whether this assignment targets a project or a plan override
 * @param scopeId project UUID or plan UUID
 * @param role functional role assigned to the model
 * @param modelId catalog model identifier
 * @param createdAt creation timestamp in UTC
 */
public record TeamAssignment(
        UUID id,
        TeamScopeType scopeType,
        UUID scopeId,
        AgentRole role,
        String modelId,
        Instant createdAt )
{
    public TeamAssignment
    {
        Objects.requireNonNull( id, "id must not be null" );
        Objects.requireNonNull( scopeType, "scopeType must not be null" );
        Objects.requireNonNull( scopeId, "scopeId must not be null" );
        Objects.requireNonNull( role, "role must not be null" );
        Objects.requireNonNull( modelId, "modelId must not be null" );
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
    }
}
