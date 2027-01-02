package se.acme.aidashboard.core;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.BlockingTaskSummary;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintAttentionSummary;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintNotActiveException;
import se.acme.aidashboard.domain.BlueprintSnapshot;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.PriorityGateBlockedException;
import se.acme.aidashboard.domain.PriorityTierView;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.domain.TaskStatus;
import se.acme.aidashboard.domain.TeamConfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure functional core implementing strict priority-tier gating, role-aware claiming, preemption, auto-unblocking,
 * and read-model snapshot assembly.
 *
 * <p>Thread safety: Stateless utility class; all methods are pure and thread-safe.</p>
 */
public final class PriorityGatePolicy
{
    private static final Comparator<Task> OLDEST_FIRST = Comparator
            .comparing( Task::createdAt )
            .thenComparing( Task::id );

    private PriorityGatePolicy()
    {
    }

    /**
     * Verifies that {@code blueprint} is in {@link BlueprintStatus#ACTIVE} state before allowing
     * Coders or Reviewers to claim, start, progress, submit, or review tasks.
     *
     * @param blueprint owning blueprint; must not be {@code null}
     * @throws BlueprintNotActiveException if {@code blueprint.status()} is not {@code ACTIVE}
     */
    public static void assertBlueprintActiveForExecution( final Blueprint blueprint )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        if( !blueprint.status().allowsAgentExecution() )
        {
            throw new BlueprintNotActiveException( blueprint.id(), blueprint.status() );
        }
    }

    /**
     * Verifies that {@code blueprint} permits adding or editing tasks ({@code DRAFT}, {@code ACTIVE}, or {@code PAUSED}).
     *
     * @param blueprint owning blueprint; must not be {@code null}
     * @throws BlueprintNotActiveException if {@code blueprint} is {@code COMPLETED} or {@code ARCHIVED}
     */
    public static void assertBlueprintAllowsPlanning( final Blueprint blueprint )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        if( !blueprint.status().allowsPlanningChanges() )
        {
            throw new BlueprintNotActiveException( blueprint.id(), blueprint.status() );
        }
    }

    /**
     * Computes the highest priority tier ({@code MIN(rank)}) that still has at least one non-terminal task.
     *
     * @param blueprintTasks all tasks belonging to a blueprint; must not be {@code null}
     * @return the active {@link Priority}, or {@link Optional#empty()} if all tasks are terminal or none exist
     */
    public static Optional<Priority> activePriorityTier( final List<Task> blueprintTasks )
    {
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        return blueprintTasks.stream()
                .filter( task -> !task.status().isTerminal() )
                .map( Task::priority )
                .min( Comparator.naturalOrder() );
    }

    /**
     * Finds all non-terminal tasks whose priority strictly outranks {@code targetPriority}.
     *
     * @param targetPriority priority being checked; must not be {@code null}
     * @param blueprintTasks all tasks belonging to the same blueprint; must not be {@code null}
     * @return unmodifiable list of higher-priority blocking task summaries ordered by priority then creation time
     */
    public static List<BlockingTaskSummary> blockingTasksFor(
            final Priority targetPriority,
            final List<Task> blueprintTasks )
    {
        Objects.requireNonNull( targetPriority, "targetPriority must not be null" );
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        return blueprintTasks.stream()
                .filter( task -> !task.status().isTerminal() )
                .filter( task -> task.priority().isHigherThan( targetPriority ) )
                .sorted( Comparator.comparing( Task::priority ).thenComparing( OLDEST_FIRST ) )
                .map( BlockingTaskSummary::fromTask )
                .toList();
    }

    /**
     * Asserts that no higher-priority non-terminal task blocks work on {@code targetPriority}.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param taskId task identifier being started, claimed, or approved; must not be {@code null}
     * @param targetPriority priority of the task; must not be {@code null}
     * @param blueprintTasks all tasks belonging to the blueprint; must not be {@code null}
     * @throws PriorityGateBlockedException if one or more higher-priority tasks remain non-terminal
     */
    public static void assertGateOpen(
            final BlueprintId blueprintId,
            final TaskId taskId,
            final Priority targetPriority,
            final List<Task> blueprintTasks )
    {
        final List<BlockingTaskSummary> blockers = blockingTasksFor( targetPriority, blueprintTasks );
        if( !blockers.isEmpty() )
        {
            final Priority active = activePriorityTier( blueprintTasks ).orElse( targetPriority );
            throw new PriorityGateBlockedException( blueprintId, taskId, targetPriority, active, blockers );
        }
    }

    /**
     * Selects the oldest claimable task in the active priority tier for {@code role}.
     *
     * @param role agent role claiming work ({@code CODER} or {@code REVIEWER}); must not be {@code null}
     * @param blueprintTasks all tasks belonging to the blueprint; must not be {@code null}
     * @return the next eligible task, or {@link Optional#empty()} if none is claimable in the active tier
     * @throws DomainValidationException if {@code role} is {@link AgentRole#ORCHESTRATOR}
     */
    public static Optional<Task> findNextClaimableTask( final AgentRole role, final List<Task> blueprintTasks )
    {
        return findNextClaimableTask( role, null, blueprintTasks );
    }

    /**
     * Finds the oldest claimable task in the highest active priority tier for {@code role}, preferring an unassigned
     * {@link TaskStatus#IN_REVIEW} task coded by a different worker when {@code role == AgentRole.REVIEWER} and
     * {@code agentId} is supplied.
     *
     * @param role claiming role ({@link AgentRole#CODER} or {@link AgentRole#REVIEWER})
     * @param agentId optional claiming agent identifier used to avoid head-of-line self-review blocking
     * @param blueprintTasks all tasks on the blueprint; must not be {@code null}
     * @return next claimable task, or {@link Optional#empty()} if none is claimable
     */
    public static Optional<Task> findNextClaimableTask(
            final AgentRole role, final String agentId, final List<Task> blueprintTasks )
    {
        Objects.requireNonNull( role, "role must not be null" );
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        if( role == AgentRole.ORCHESTRATOR )
        {
            throw new DomainValidationException( "claim_next_task supports CODER or REVIEWER roles only" );
        }
        final Optional<Priority> activeTier = activePriorityTier( blueprintTasks );
        if( activeTier.isEmpty() )
        {
            return Optional.empty();
        }
        final Priority active = activeTier.get();
        final List<Task> eligible = blueprintTasks.stream()
                .filter( task -> task.priority().equals( active ) )
                .filter( task -> isClaimableBy( role, task ) )
                .toList();
        if( role == AgentRole.REVIEWER && agentId != null && !agentId.isBlank() )
        {
            final String reviewer = agentId.trim();
            final Optional<Task> independent = eligible.stream()
                    .filter( task -> !reviewer.equals( task.coderAgent() ) )
                    .min( OLDEST_FIRST );
            if( independent.isPresent() )
            {
                return independent;
            }
        }
        return eligible.stream().min( OLDEST_FIRST );
    }

    /**
     * Identifies lower-priority {@link TaskStatus#IN_PROGRESS} tasks that must be preempted to {@link TaskStatus#BLOCKED}
     * when a higher-priority task is added or reopened.
     *
     * @param incomingPriority priority of the newly added or reopened task; must not be {@code null}
     * @param blueprintTasks all existing tasks on the blueprint; must not be {@code null}
     * @return unmodifiable list of tasks to transition to {@code BLOCKED} ({@code PREEMPTED_BY_HIGHER_PRIORITY})
     */
    public static List<Task> tasksToPreempt( final Priority incomingPriority, final List<Task> blueprintTasks )
    {
        Objects.requireNonNull( incomingPriority, "incomingPriority must not be null" );
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        return blueprintTasks.stream()
                .filter( task -> task.status() == TaskStatus.IN_PROGRESS )
                .filter( task -> incomingPriority.isHigherThan( task.priority() ) )
                .sorted( OLDEST_FIRST )
                .toList();
    }

    /**
     * Identifies tasks in the newly active priority tier that were preempted by a higher priority and should
     * automatically return to {@link TaskStatus#TODO}.
     *
     * @param blueprintTasksAfterCompletion full task list reflecting the just-completed or cancelled task; must not be {@code null}
     * @return unmodifiable list of preempted tasks in the active tier to transition back to {@code TODO}
     */
    public static List<Task> tasksToAutoUnblock( final List<Task> blueprintTasksAfterCompletion )
    {
        Objects.requireNonNull( blueprintTasksAfterCompletion, "blueprintTasksAfterCompletion must not be null" );
        final Optional<Priority> activeTier = activePriorityTier( blueprintTasksAfterCompletion );
        if( activeTier.isEmpty() )
        {
            return List.of();
        }
        final Priority active = activeTier.get();
        return blueprintTasksAfterCompletion.stream()
                .filter( task -> task.priority().equals( active ) )
                .filter( task -> task.status() == TaskStatus.BLOCKED )
                .filter( task -> task.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
                .sorted( OLDEST_FIRST )
                .toList();
    }

    /**
     * Builds an immutable {@link BlueprintSnapshot} with an empty attention summary.
     *
     * @param blueprint blueprint metadata; must not be {@code null}
     * @param effectiveTeam effective team configuration; must not be {@code null}
     * @param blueprintTasks all tasks belonging to the blueprint; must not be {@code null}
     * @return immutable {@link BlueprintSnapshot}
     */
    public static BlueprintSnapshot buildBlueprintSnapshot(
            final Blueprint blueprint,
            final TeamConfig effectiveTeam,
            final List<Task> blueprintTasks )
    {
        return buildBlueprintSnapshot( blueprint, effectiveTeam, blueprintTasks, BlueprintAttentionSummary.empty() );
    }

    /**
     * Builds an immutable {@link BlueprintSnapshot} with dynamic priority lanes ({@code P0..P(N-1)}), computed gate
     * flags, and human-attention observability indicators.
     *
     * @param blueprint blueprint metadata; must not be {@code null}
     * @param effectiveTeam effective team configuration; must not be {@code null}
     * @param blueprintTasks all tasks belonging to the blueprint; must not be {@code null}
     * @param attention computed human-attention summary; must not be {@code null}
     * @return immutable {@link BlueprintSnapshot}
     */
    public static BlueprintSnapshot buildBlueprintSnapshot(
            final Blueprint blueprint,
            final TeamConfig effectiveTeam,
            final List<Task> blueprintTasks,
            final BlueprintAttentionSummary attention )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        Objects.requireNonNull( effectiveTeam, "effectiveTeam must not be null" );
        Objects.requireNonNull( blueprintTasks, "blueprintTasks must not be null" );
        Objects.requireNonNull( attention, "attention must not be null" );

        final Optional<Priority> activeTier = activePriorityTier( blueprintTasks );
        final int totalTasks = blueprintTasks.size();
        final int completedTasks = ( int ) blueprintTasks.stream()
                .filter( task -> task.status().isTerminal() )
                .count();
        final int completionPercent = totalTasks == 0
                ? 0
                : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );

        final List<PriorityTierView> tiers = new ArrayList<>( blueprint.priorityLevels() );
        for( int rank = 0; rank < blueprint.priorityLevels(); rank++ )
        {
            final Priority tierPriority = Priority.ofRank( rank );
            final List<BlockingTaskSummary> blockers = blockingTasksFor( tierPriority, blueprintTasks );
            final boolean locked = !blockers.isEmpty();
            final boolean active = activeTier.map( tierPriority::equals ).orElse( false );
            final String lockedBy = locked ? activeTier.map( Priority::label ).orElse( null ) : null;
            final List<Task> tierTasks = blueprintTasks.stream()
                    .filter( task -> task.priority().equals( tierPriority ) )
                    .sorted( OLDEST_FIRST )
                    .toList();
            tiers.add( new PriorityTierView(
                    rank,
                    tierPriority.label(),
                    locked,
                    active,
                    lockedBy,
                    blockers,
                    tierTasks ) );
        }

        return new BlueprintSnapshot(
                blueprint,
                effectiveTeam,
                activeTier.map( Priority::label ).orElse( null ),
                totalTasks,
                completedTasks,
                completionPercent,
                tiers,
                attention );
    }

    private static boolean isClaimableBy( final AgentRole role, final Task task )
    {
        if( role == AgentRole.CODER )
        {
            return task.status() == TaskStatus.TODO;
        }
        if( role == AgentRole.REVIEWER )
        {
            return task.status() == TaskStatus.IN_REVIEW && task.reviewerAgent() == null;
        }
        return false;
    }
}
