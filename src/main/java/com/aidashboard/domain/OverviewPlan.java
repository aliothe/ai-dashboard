package com.aidashboard.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * Represents an overview plan under a project containing prioritized tasks and a configurable number of priority tiers.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param id unique plan identifier
 * @param projectId owning project identifier
 * @param title plan title
 * @param summaryMarkdown overview plan description in Markdown
 * @param status lifecycle status
 * @param priorityLevels configured number of priority tiers ({@code 1..10}, default {@code 3})
 * @param defaultPlan {@code true} if this plan is the project's automatically created default plan
 * @param createdAt creation timestamp in UTC
 * @param updatedAt last update timestamp in UTC
 */
public record OverviewPlan(
        String id,
        String projectId,
        String title,
        String summaryMarkdown,
        PlanStatus status,
        int priorityLevels,
        boolean defaultPlan,
        Instant createdAt,
        Instant updatedAt )
{
    public OverviewPlan
    {
        if( id == null || id.isBlank() )
        {
            throw new DomainValidationException( "Plan id must not be blank" );
        }
        if( projectId == null || projectId.isBlank() )
        {
            throw new DomainValidationException( "Plan projectId must not be blank" );
        }
        if( title == null || title.isBlank() )
        {
            throw new DomainValidationException( "Plan title must not be blank" );
        }
        summaryMarkdown = summaryMarkdown == null ? "" : summaryMarkdown;
        Objects.requireNonNull( status, "status must not be null" );
        Priority.validateLevelCount( priorityLevels );
        Objects.requireNonNull( createdAt, "createdAt must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        id = id.trim();
        projectId = projectId.trim();
        title = title.trim();
    }
}
