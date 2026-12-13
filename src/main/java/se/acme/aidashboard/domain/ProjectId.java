package se.acme.aidashboard.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Objects;
import java.util.UUID;

/**
 * Strongly typed {@link UUID}-backed identifier for a {@link Project}.
 *
 * <p>Stored as {@code TEXT} in SQLite and serialized as a standard UUID string in JSON and MCP payloads.</p>
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param value underlying UUID; must not be {@code null}
 */
public record ProjectId( UUID value ) implements Comparable<ProjectId>
{
    public ProjectId
    {
        Objects.requireNonNull( value, "ProjectId value must not be null" );
    }

    /**
     * Generates a new random {@link ProjectId}.
     *
     * @return new unique {@link ProjectId}
     */
    public static ProjectId random()
    {
        return new ProjectId( UUID.randomUUID() );
    }

    /**
     * Wraps an existing {@link UUID}.
     *
     * @param value UUID value; must not be {@code null}
     * @return corresponding {@link ProjectId}
     */
    public static ProjectId of( final UUID value )
    {
        return new ProjectId( value );
    }

    /**
     * Parses a canonical UUID string into a {@link ProjectId}.
     *
     * @param raw UUID string; must not be {@code null} or blank
     * @return parsed {@link ProjectId}
     * @throws DomainValidationException if {@code raw} is not a valid UUID
     */
    @JsonCreator
    public static ProjectId parse( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "projectId must not be blank" );
        }
        try
        {
            return new ProjectId( UUID.fromString( raw.trim() ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException( "Invalid projectId UUID: '" + raw + "'" );
        }
    }

    @JsonValue
    @Override
    public String toString()
    {
        return value.toString();
    }

    @Override
    public int compareTo( final ProjectId other )
    {
        return this.value.compareTo( other.value );
    }
}
