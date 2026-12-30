package se.acme.aidashboard.core;

import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintAttentionSummary;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.BlueprintSummary;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.Project;
import se.acme.aidashboard.domain.ProjectSummary;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TeamConfig;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Computes immutable per-blueprint and multi-blueprint project summaries from domain snapshots.
 *
 * <p>Thread safety: Stateless utility class; all methods are pure and thread-safe.</p>
 */
public final class ProjectSummaryPolicy
{
    private ProjectSummaryPolicy()
    {
    }

    /**
     * Builds an immutable {@link BlueprintSummary} from a blueprint's tasks, events, and team override state.
     *
     * @param blueprint blueprint metadata; must not be {@code null}
     * @param blueprintTasks tasks belonging to {@code blueprint}; must not be {@code null}
     * @param blueprintEvents chronological task events for {@code blueprint}; must not be {@code null}
     * @param blueprintOverrideApplied {@code true} if the blueprint defines any team role override
     * @param now current UTC instant; must not be {@code null}
     * @param staleThreshold idle duration after which an active claimed task is considered stale; must not be {@code null}
     * @return immutable {@link BlueprintSummary}
     */
    public static BlueprintSummary buildBlueprintSummary(
            final Blueprint blueprint,
            final List<Task> blueprintTasks,
            final List<TaskEvent> blueprintEvents,
            final boolean blueprintOverrideApplied,
            final Instant now,
            final Duration staleThreshold )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        Objects.requireNonNull( blueprintEvents, "blueprintEvents must not be null" );
        Objects.requireNonNull( now, "now must not be null" );
        Objects.requireNonNull( staleThreshold, "staleThreshold must not be null" );

        final String activePriorityTier = PriorityGatePolicy.activePriorityTier( blueprintTasks )
                .map( Priority::label )
                .orElse( null );
        final int totalTasks = blueprintTasks.size();
        final int completedTasks = ( int ) blueprintTasks.stream()
                .filter( task -> task.status().isTerminal() )
                .count();
        final int completionPercent = totalTasks == 0
                ? 0
                : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );
        final BlueprintAttentionSummary attention = ObservabilityPolicy.evaluateBlueprintAttention(
                blueprint, blueprintTasks, blueprintEvents, now, staleThreshold );

        return new BlueprintSummary(
                blueprint,
                activePriorityTier,
                totalTasks,
                completedTasks,
                completionPercent,
                attention.awaitingUserInputTaskIds().size(),
                attention.needsHumanCount(),
                blueprintOverrideApplied );
    }

    /**
     * Aggregates per-blueprint summaries into a project summary, excluding {@link BlueprintStatus#ARCHIVED} blueprints
     * from active task rollups and active priority calculation.
     *
     * @param project project metadata; must not be {@code null}
     * @param projectTeam default project-level team configuration; must not be {@code null}
     * @param blueprintSummaries ordered blueprint summaries for {@code project}; must not be {@code null}
     * @return immutable {@link ProjectSummary}
     */
    public static ProjectSummary buildProjectSummary(
            final Project project,
            final TeamConfig projectTeam,
            final List<BlueprintSummary> blueprintSummaries )
    {
        Objects.requireNonNull( project, "project must not be null" );
        Objects.requireNonNull( projectTeam, "projectTeam must not be null" );
        Objects.requireNonNull( blueprintSummaries, "blueprintSummaries must not be null" );

        final List<BlueprintSummary> nonArchived = blueprintSummaries.stream()
                .filter( summary -> summary.blueprint().status() != BlueprintStatus.ARCHIVED )
                .toList();

        final BlueprintId defaultBlueprintId = selectDefaultBlueprintId( blueprintSummaries, nonArchived );

        final String activePriorityTier = nonArchived.stream()
                .map( BlueprintSummary::activePriorityTier )
                .filter( Objects::nonNull )
                .map( Priority::parse )
                .min( Comparator.naturalOrder() )
                .map( Priority::label )
                .orElse( null );

        int totalTasks = 0;
        int completedTasks = 0;
        int awaitingUserInputCount = 0;
        for( final BlueprintSummary summary : nonArchived )
        {
            totalTasks += summary.totalTasks();
            completedTasks += summary.completedTasks();
            awaitingUserInputCount += summary.awaitingUserInputCount();
        }
        final int completionPercent = totalTasks == 0
                ? 0
                : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );

        return new ProjectSummary(
                project,
                projectTeam,
                defaultBlueprintId,
                blueprintSummaries.size(),
                totalTasks,
                completedTasks,
                completionPercent,
                activePriorityTier,
                awaitingUserInputCount,
                blueprintSummaries );
    }

    /**
     * Selects the oldest remaining non-archived sibling blueprint to promote as default when archiving the current
     * default blueprint.
     *
     * @param projectBlueprints all blueprints belonging to the project; must not be {@code null}
     * @param excludedBlueprintId blueprint being archived; must not be {@code null}
     * @return oldest non-archived sibling blueprint, or {@link Optional#empty()} if none remain
     */
    public static Optional<Blueprint> selectFallbackDefault(
            final List<Blueprint> projectBlueprints,
            final BlueprintId excludedBlueprintId )
    {
        Objects.requireNonNull( projectBlueprints, "projectBlueprints must not be null" );
        Objects.requireNonNull( excludedBlueprintId, "excludedBlueprintId must not be null" );
        return projectBlueprints.stream()
                .filter( blueprint -> !blueprint.id().equals( excludedBlueprintId ) )
                .filter( blueprint -> blueprint.status() != BlueprintStatus.ARCHIVED )
                .min( Comparator.comparing( Blueprint::createdAt ).thenComparing( Blueprint::id ) );
    }

    private static BlueprintId selectDefaultBlueprintId(
            final List<BlueprintSummary> allSummaries,
            final List<BlueprintSummary> nonArchived )
    {
        for( final BlueprintSummary summary : nonArchived )
        {
            if( summary.blueprint().defaultBlueprint() )
            {
                return summary.blueprint().id();
            }
        }
        if( !nonArchived.isEmpty() )
        {
            return nonArchived.getFirst().blueprint().id();
        }
        if( !allSummaries.isEmpty() )
        {
            return allSummaries.getFirst().blueprint().id();
        }
        return null;
    }
}
