package se.acme.aidashboard.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Objects;
import java.util.UUID;

/**
 * Strongly typed {@link UUID}-backed identifier for a {@link Task}.
 *
 * <p>Stored as {@code TEXT} in SQLite and serialized as a standard UUID string in JSON and MCP payloads.</p>
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param value underlying UUID; must not be {@code null}
 */
public record TaskId( UUID value ) implements Comparable<TaskId>
{
    public TaskId
    {
        Objects.requireNonNull( value, "TaskId value must not be null" );
    }

    /**
     * Generates a new random {@link TaskId}.
     *
     * @return new unique {@link TaskId}
     */
    public static TaskId random()
    {
        return new TaskId( UUID.randomUUID() );
    }

    /**
     * Wraps an existing {@link UUID}.
     *
     * @param value UUID value; must not be {@code null}
     * @return corresponding {@link TaskId}
     */
    public static TaskId of( final UUID value )
    {
        return new TaskId( value );
    }

    /**
     * Parses a canonical UUID string into a {@link TaskId}.
     *
     * @param raw UUID string; must not be {@code null} or blank
     * @return parsed {@link TaskId}
     * @throws DomainValidationException if {@code raw} is not a valid UUID
     */
    @JsonCreator
    public static TaskId parse( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "taskId must not be blank" );
        }
        try
        {
            return new TaskId( UUID.fromString( raw.trim() ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException( "Invalid taskId UUID: '" + raw + "'" );
        }
    }

    @JsonValue
    @Override
    public String toString()
    {
        return value.toString();
    }

    @Override
    public int compareTo( final TaskId other )
    {
        return this.value.compareTo( other.value );
    }
}
