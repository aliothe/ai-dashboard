package com.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents a persisted assignment of a model to a role on either a project or an overview plan.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique assignment identifier
 * @param scopeType whether this assignment targets a project or a plan override
 * @param scopeId project ID or plan ID
 * @param role functional role assigned to the model
 * @param modelId catalog model identifier
 * @param createdAt creation timestamp in UTC
 */
public record TeamAssignment(
        String id,
        TeamScopeType scopeType,
        String scopeId,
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
