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
 */
public record ModelDefinition(
        String id,
        String displayName,
        String provider,
        boolean enabled,
        Instant createdAt )
{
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
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        id = id.trim();
        displayName = displayName.trim();
        provider = provider.trim();
    }
}
