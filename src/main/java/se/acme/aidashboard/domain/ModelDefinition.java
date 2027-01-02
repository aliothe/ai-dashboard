package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents an AI model registered in the local catalog and selectable for team roles.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique model identifier (for example, {@code "claude-sonnet-4"})
 * @param displayName human-readable model label
 * @param provider vendor or local runtime (for example, {@code "Anthropic"}, {@code "Ollama"})
 * @param enabled whether you can assign this model to new or updated teams
 * @param createdAt creation timestamp in UTC
 * @param harnessName normalized harness name, or {@code null} for an unscoped model
 * @param sourceId synchronization source within the harness, or {@code null} for an unscoped model
 * @param nativeId identifier understood by the harness
 */
public record ModelDefinition(
        String id,
        String displayName,
        String provider,
        boolean enabled,
        Instant createdAt,
        String harnessName,
        String sourceId,
        String nativeId )
{
    /**
     * Creates an unscoped model for manual registration.
     *
     * @param id stable dashboard model identifier
     * @param displayName human-readable label
     * @param provider model vendor or runtime
     * @param enabled whether the model can be assigned to teams
     * @param createdAt creation timestamp in UTC
     */
    public ModelDefinition(
            final String id, final String displayName, final String provider, final boolean enabled, final Instant createdAt )
    {
        this( id, displayName, provider, enabled, createdAt, null, null, id == null ? null : id.trim() );
    }

    public ModelDefinition
    {
        if( id == null || id.isBlank() )
        {
            throw new DomainValidationException( "Model id must not be blank" );
        }
        if( displayName == null || displayName.isBlank() )
        {
            throw new DomainValidationException( "Model displayName must not be blank" );
        }
        if( provider == null || provider.isBlank() )
        {
            throw new DomainValidationException( "Model provider must not be blank" );
        }
        if( ( harnessName == null ) != ( sourceId == null )
                || harnessName != null && ( harnessName.isBlank() || sourceId.isBlank() )
                || nativeId == null || nativeId.isBlank() )
        {
            throw new DomainValidationException( "Model source and native identifier are invalid" );
        }
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        id = id.trim();
        displayName = displayName.trim();
        provider = provider.trim();
    }
}
