package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Read-only project summary displayed in project lists and MCP discovery tools.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param project project metadata
 * @param team default project-level team configuration
 * @param defaultBlueprintId identifier of the default blueprint, or {@code null} if none exists
 * @param blueprintCount total number of blueprints in this project
 * @param totalTasks total tasks across all blueprints in this project
 * @param completedTasks completed or cancelled tasks across all blueprints
 * @param completionPercent overall completion percentage ({@code 0..100})
 * @param activePriorityTier active priority tier of the default blueprint, or {@code null} if complete
 * @param awaitingUserInputCount number of tasks across this project blocked waiting on user input
 */
public record ProjectSummary(
        Project project,
        TeamConfig team,
        BlueprintId defaultBlueprintId,
        int blueprintCount,
        int totalTasks,
        int completedTasks,
        int completionPercent,
        String activePriorityTier,
        int awaitingUserInputCount )
{
    public ProjectSummary
    {
        Objects.requireNonNull( project, "project must not be null" );
        Objects.requireNonNull( team, "team must not be null" );
        awaitingUserInputCount = Math.max( 0, awaitingUserInputCount );
    }
}
