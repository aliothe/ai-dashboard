package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents a top-level project grouping one or more blueprints and a default model team.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique UUID-backed project identifier
 * @param name display name of the project
 * @param description project overview description
 * @param status lifecycle status
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 */
public record Project(
        ProjectId id,
        String name,
        String description,
        ProjectStatus status,
        Instant createdAt,
        Instant updatedAt )
{
    public Project
    {
        Objects.requireNonNull( id, "Project id must not be null" );
        if( name == null || name.isBlank() )
        {
            throw new DomainValidationException( "Project name must not be blank" );
        }
        description = description == null ? "" : description.trim();
        Objects.requireNonNull( status, "status must not be null" );
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        name = name.trim();
    }
}
