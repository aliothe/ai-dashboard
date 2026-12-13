package se.acme.aidashboard.domain;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Objects;
import java.util.UUID;

/**
 * Strongly typed {@link UUID}-backed identifier for a {@link Blueprint}.
 *
 * <p>Stored as {@code TEXT} in SQLite and serialized as a standard UUID string in JSON and MCP payloads.</p>
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param value underlying UUID; must not be {@code null}
 */
public record BlueprintId( UUID value ) implements Comparable<BlueprintId>
{
    public BlueprintId
    {
        Objects.requireNonNull( value, "BlueprintId value must not be null" );
    }

    /**
     * Generates a new random {@link BlueprintId}.
     *
     * @return new unique {@link BlueprintId}
     */
    public static BlueprintId random()
    {
        return new BlueprintId( UUID.randomUUID() );
    }

    /**
     * Wraps an existing {@link UUID}.
     *
     * @param value UUID value; must not be {@code null}
     * @return corresponding {@link BlueprintId}
     */
    public static BlueprintId of( final UUID value )
    {
        return new BlueprintId( value );
    }

    /**
     * Parses a canonical UUID string into a {@link BlueprintId}.
     *
     * @param raw UUID string; must not be {@code null} or blank
     * @return parsed {@link BlueprintId}
     * @throws DomainValidationException if {@code raw} is not a valid UUID
     */
    @JsonCreator
    public static BlueprintId parse( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "blueprintId must not be blank" );
        }
        try
        {
            return new BlueprintId( UUID.fromString( raw.trim() ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException( "Invalid blueprintId UUID: '" + raw + "'" );
        }
    }

    @JsonValue
    @Override
    public String toString()
    {
        return value.toString();
    }

    @Override
    public int compareTo( final BlueprintId other )
    {
        return this.value.compareTo( other.value );
    }
}
