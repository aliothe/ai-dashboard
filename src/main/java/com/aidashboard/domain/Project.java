package com.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents a top-level project grouping one or more overview plans and a default model team.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique project identifier
 * @param name display name of the project
 * @param description project overview description
 * @param status lifecycle status
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 */
public record Project(
        String id,
        String name,
        String description,
        ProjectStatus status,
        Instant createdAt,
        Instant updatedAt )
{
    public Project
    {
        if( id == null || id.isBlank() )
        {
            throw new DomainValidationException( "Project id must not be blank" );
        }
        if( name == null || name.isBlank() )
        {
            throw new DomainValidationException( "Project name must not be blank" );
        }
        description = description == null ? "" : description.trim();
        Objects.requireNonNull( status, "status must not be null" );
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        id = id.trim();
        name = name.trim();
    }
}
