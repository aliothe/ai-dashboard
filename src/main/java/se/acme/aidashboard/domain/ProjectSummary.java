package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Summarizes a project for project lists and MCP discovery tools, including per-blueprint progress and gate state.
 *
 * <p>Thread safety: Immutable value object containing an unmodifiable blueprint summary list.</p>
 *
 * @param project project metadata
 * @param team default project-level team configuration
 * @param defaultBlueprintId identifier of the primary non-archived default blueprint, or {@code null} if none exists
 * @param blueprintCount total number of blueprints in this project
 * @param totalTasks total tasks across all non-archived blueprints in this project
 * @param completedTasks completed or cancelled tasks across all non-archived blueprints
 * @param completionPercent overall completion percentage ({@code 0..100}) across non-archived blueprints
 * @param activePriorityTier highest-urgency active priority tier across non-archived blueprints, or {@code null} if complete
 * @param awaitingUserInputCount number of tasks across non-archived blueprints blocked waiting on user input
 * @param blueprints ordered summaries of all blueprints belonging to this project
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
        int awaitingUserInputCount,
        List<BlueprintSummary> blueprints )
{
    public ProjectSummary
    {
        Objects.requireNonNull( project, "project must not be null" );
        Objects.requireNonNull( team, "team must not be null" );
        awaitingUserInputCount = Math.max( 0, awaitingUserInputCount );
        blueprints = blueprints == null ? List.of() : List.copyOf( blueprints );
    }

    /**
     * Creates a project summary with an empty blueprint summary list.
     *
     * @param project project metadata
     * @param team default project-level team configuration
     * @param defaultBlueprintId identifier of the default blueprint, or {@code null} if none exists
     * @param blueprintCount total number of blueprints in this project
     * @param totalTasks total tasks across non-archived blueprints
     * @param completedTasks terminal tasks across non-archived blueprints
     * @param completionPercent completion percentage ({@code 0..100})
     * @param activePriorityTier highest-urgency active priority tier, or {@code null}
     * @param awaitingUserInputCount count of tasks awaiting user input
     */
    public ProjectSummary(
            final Project project,
            final TeamConfig team,
            final BlueprintId defaultBlueprintId,
            final int blueprintCount,
            final int totalTasks,
            final int completedTasks,
            final int completionPercent,
            final String activePriorityTier,
            final int awaitingUserInputCount )
    {
        this(
                project,
                team,
                defaultBlueprintId,
                blueprintCount,
                totalTasks,
                completedTasks,
                completionPercent,
                activePriorityTier,
                awaitingUserInputCount,
                List.of() );
    }
}
