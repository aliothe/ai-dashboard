package se.acme.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents a blueprint under a project containing prioritized tasks and a configurable number of priority tiers.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique UUID-backed blueprint identifier
 * @param projectId owning project identifier
 * @param title blueprint title
 * @param summaryMarkdown blueprint architectural summary in Markdown
 * @param status lifecycle status
 * @param priorityLevels configured number of priority tiers ({@code 1..10}, default {@code 3})
 * @param defaultBlueprint {@code true} if this blueprint is the project's automatically created default blueprint
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 */
public record Blueprint(
        BlueprintId id,
        ProjectId projectId,
        String title,
        String summaryMarkdown,
        BlueprintStatus status,
        int priorityLevels,
        boolean defaultBlueprint,
        Instant createdAt,
        Instant updatedAt )
{
    public Blueprint
    {
        Objects.requireNonNull( id, "Blueprint id must not be null" );
        Objects.requireNonNull( projectId, "Blueprint projectId must not be null" );
        if( title == null || title.isBlank() )
        {
            throw new DomainValidationException( "Blueprint title must not be blank" );
        }
        summaryMarkdown = summaryMarkdown == null ? "" : summaryMarkdown;
        Objects.requireNonNull( status, "status must not be null" );
        Priority.validateLevelCount( priorityLevels );
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        title = title.trim();
    }
}
