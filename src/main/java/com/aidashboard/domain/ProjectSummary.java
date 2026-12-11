package com.aidashboard.domain;

import java.util.Objects;

/**
 * Read-only project summary displayed in project lists and MCP discovery tools.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param project project metadata
 * @param team default project-level team configuration
 * @param defaultPlanId identifier of the default overview plan, or {@code null} if none exists
 * @param planCount total number of overview plans in this project
 * @param totalTasks total tasks across all plans in this project
 * @param completedTasks completed or cancelled tasks across all plans
 * @param completionPercent overall completion percentage ({@code 0..100})
 * @param activePriorityTier active priority tier of the default plan, or {@code null} if complete
 */
public record ProjectSummary(
        Project project,
        TeamConfig team,
        String defaultPlanId,
        int planCount,
        int totalTasks,
        int completedTasks,
        int completionPercent,
        String activePriorityTier )
{
    public ProjectSummary
    {
        Objects.requireNonNull( project, "project must not be null" );
        Objects.requireNonNull( team, "team must not be null" );
    }
}
