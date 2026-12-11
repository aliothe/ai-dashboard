package com.aidashboard.core;

import com.aidashboard.domain.AgentRole;
import com.aidashboard.domain.BlockedReason;
import com.aidashboard.domain.BlockingTaskSummary;
import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanSnapshot;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.PriorityGateBlockedException;
import com.aidashboard.domain.PriorityTierView;
import com.aidashboard.domain.Task;
import com.aidashboard.domain.TaskStatus;
import com.aidashboard.domain.TeamConfig;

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
     * Computes the highest priority tier ({@code MIN(rank)}) that still has at least one non-terminal task.
     *
     * @param planTasks all tasks belonging to a plan; must not be {@code null}
     * @return the active {@link Priority}, or {@link Optional#empty()} if all tasks are terminal or none exist
     */
    public static Optional<Priority> activePriorityTier( final List<Task> planTasks )
    {
        Objects.requireNonNull( planTasks, "planTasks must not be null" );
        return planTasks.stream()
                .filter( task -> !task.status().isTerminal() )
                .map( Task::priority )
                .min( Comparator.naturalOrder() );
    }

    /**
     * Finds all non-terminal tasks whose priority strictly outranks {@code targetPriority}.
     *
     * @param targetPriority priority being checked; must not be {@code null}
     * @param planTasks all tasks belonging to the same plan; must not be {@code null}
     * @return unmodifiable list of higher-priority blocking task summaries ordered by priority then creation time
     */
    public static List<BlockingTaskSummary> blockingTasksFor(
            final Priority targetPriority,
            final List<Task> planTasks )
    {
        Objects.requireNonNull( targetPriority, "targetPriority must not be null" );
        Objects.requireNonNull( planTasks, "planTasks must not be null" );
        return planTasks.stream()
                .filter( task -> !task.status().isTerminal() )
                .filter( task -> task.priority().isHigherThan( targetPriority ) )
                .sorted( Comparator.comparing( Task::priority ).thenComparing( OLDEST_FIRST ) )
                .map( BlockingTaskSummary::fromTask )
                .toList();
    }

    /**
     * Asserts that no higher-priority non-terminal task blocks work on {@code targetPriority}.
     *
     * @param planId plan identifier; must not be {@code null}
     * @param taskId task identifier being started, claimed, or approved; must not be {@code null}
     * @param targetPriority priority of the task; must not be {@code null}
     * @param planTasks all tasks belonging to the plan; must not be {@code null}
     * @throws PriorityGateBlockedException if one or more higher-priority tasks remain non-terminal
     */
    public static void assertGateOpen(
            final String planId,
            final String taskId,
            final Priority targetPriority,
            final List<Task> planTasks )
    {
        final List<BlockingTaskSummary> blockers = blockingTasksFor( targetPriority, planTasks );
        if( !blockers.isEmpty() )
        {
            final Priority active = activePriorityTier( planTasks ).orElse( targetPriority );
            throw new PriorityGateBlockedException( planId, taskId, targetPriority, active, blockers );
        }
    }

    /**
     * Selects the oldest claimable task in the active priority tier for {@code role}.
     *
     * <p>For {@link AgentRole#CODER}, selects the oldest {@link TaskStatus#TODO} task in the active tier.
     * For {@link AgentRole#REVIEWER}, selects the oldest {@link TaskStatus#IN_REVIEW} task with no reviewer assigned
     * in the active tier. Never crosses into a lower priority tier while higher-priority tasks remain non-terminal.</p>
     *
     * @param role agent role claiming work ({@code CODER} or {@code REVIEWER}); must not be {@code null}
     * @param planTasks all tasks belonging to the plan; must not be {@code null}
     * @return the next eligible task, or {@link Optional#empty()} if none is claimable in the active tier
     * @throws DomainValidationException if {@code role} is {@link AgentRole#ORCHESTRATOR}
     */
    public static Optional<Task> findNextClaimableTask( final AgentRole role, final List<Task> planTasks )
    {
        Objects.requireNonNull( role, "role must not be null" );
        Objects.requireNonNull( planTasks, "planTasks must not be null" );
        if( role == AgentRole.ORCHESTRATOR )
        {
            throw new DomainValidationException( "claim_next_task supports CODER or REVIEWER roles only" );
        }
        final Optional<Priority> activeTier = activePriorityTier( planTasks );
        if( activeTier.isEmpty() )
        {
            return Optional.empty();
        }
        final Priority active = activeTier.get();
        return planTasks.stream()
                .filter( task -> task.priority().equals( active ) )
                .filter( task -> isClaimableBy( role, task ) )
                .min( OLDEST_FIRST );
    }

    /**
     * Identifies lower-priority {@link TaskStatus#IN_PROGRESS} tasks that must be preempted to {@link TaskStatus#BLOCKED}
     * when a higher-priority task is added or reopened.
     *
     * <p>Tasks already in {@link TaskStatus#IN_REVIEW} are preserved in {@code IN_REVIEW} so submitted coder work is
     * not lost, while the priority gate prevents reviewers from claiming or approving them until the higher tier finishes.</p>
     *
     * @param incomingPriority priority of the newly added or reopened task; must not be {@code null}
     * @param planTasks all existing tasks on the plan; must not be {@code null}
     * @return unmodifiable list of tasks to transition to {@code BLOCKED} ({@code PREEMPTED_BY_HIGHER_PRIORITY})
     */
    public static List<Task> tasksToPreempt( final Priority incomingPriority, final List<Task> planTasks )
    {
        Objects.requireNonNull( incomingPriority, "incomingPriority must not be null" );
        Objects.requireNonNull( planTasks, "planTasks must not be null" );
        return planTasks.stream()
                .filter( task -> task.status() == TaskStatus.IN_PROGRESS )
                .filter( task -> incomingPriority.isHigherThan( task.priority() ) )
                .sorted( OLDEST_FIRST )
                .toList();
    }

    /**
     * Identifies tasks in the newly active priority tier that were preempted by a higher priority and should
     * automatically return to {@link TaskStatus#TODO}.
     *
     * <p>Tasks blocked with {@link BlockedReason#MANUAL} are never returned by this method.</p>
     *
     * @param planTasksAfterCompletion full task list reflecting the just-completed or cancelled task; must not be {@code null}
     * @return unmodifiable list of preempted tasks in the active tier to transition back to {@code TODO}
     */
    public static List<Task> tasksToAutoUnblock( final List<Task> planTasksAfterCompletion )
    {
        Objects.requireNonNull( planTasksAfterCompletion, "planTasksAfterCompletion must not be null" );
        final Optional<Priority> activeTier = activePriorityTier( planTasksAfterCompletion );
        if( activeTier.isEmpty() )
        {
            return List.of();
        }
        final Priority active = activeTier.get();
        return planTasksAfterCompletion.stream()
                .filter( task -> task.priority().equals( active ) )
                .filter( task -> task.status() == TaskStatus.BLOCKED )
                .filter( task -> task.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
                .sorted( OLDEST_FIRST )
                .toList();
    }

    /**
     * Builds an immutable {@link PlanSnapshot} with dynamic priority lanes ({@code P0..P(N-1)}) and computed gate flags.
     *
     * @param plan overview plan metadata; must not be {@code null}
     * @param effectiveTeam effective team configuration; must not be {@code null}
     * @param planTasks all tasks belonging to the plan; must not be {@code null}
     * @return immutable {@link PlanSnapshot}
     */
    public static PlanSnapshot buildPlanSnapshot(
            final OverviewPlan plan,
            final TeamConfig effectiveTeam,
            final List<Task> planTasks )
    {
        Objects.requireNonNull( plan, "plan must not be null" );
        Objects.requireNonNull( effectiveTeam, "effectiveTeam must not be null" );
        Objects.requireNonNull( planTasks, "planTasks must not be null" );

        final Optional<Priority> activeTier = activePriorityTier( planTasks );
        final int totalTasks = planTasks.size();
        final int completedTasks = ( int ) planTasks.stream()
                .filter( task -> task.status().isTerminal() )
                .count();
        final int completionPercent = totalTasks == 0
                ? 0
                : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );

        final List<PriorityTierView> tiers = new ArrayList<>( plan.priorityLevels() );
        for( int rank = 0; rank < plan.priorityLevels(); rank++ )
        {
            final Priority tierPriority = Priority.ofRank( rank );
            final List<BlockingTaskSummary> blockers = blockingTasksFor( tierPriority, planTasks );
            final boolean locked = !blockers.isEmpty();
            final boolean active = activeTier.map( tierPriority::equals ).orElse( false );
            final String lockedBy = locked ? activeTier.map( Priority::label ).orElse( null ) : null;
            final List<Task> tierTasks = planTasks.stream()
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

        return new PlanSnapshot(
                plan,
                effectiveTeam,
                activeTier.map( Priority::label ).orElse( null ),
                totalTasks,
                completedTasks,
                completionPercent,
                tiers );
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
