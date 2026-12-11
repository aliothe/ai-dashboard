package com.aidashboard.core

import com.aidashboard.domain.AgentRole
import com.aidashboard.domain.BlockedReason
import com.aidashboard.domain.DomainValidationException
import com.aidashboard.domain.OverviewPlan
import com.aidashboard.domain.PlanSnapshot
import com.aidashboard.domain.PlanStatus
import com.aidashboard.domain.Priority
import com.aidashboard.domain.PriorityGateBlockedException
import com.aidashboard.domain.Task
import com.aidashboard.domain.TaskStatus
import com.aidashboard.domain.TeamConfig
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant

class PriorityGatePolicySpec extends Specification
{
    private static final Instant T0 = Instant.parse( "2026-12-11T10:00:00Z" )

    @Unroll
    def "Priority.parse parses '#input' into rank #expectedRank and label '#expectedLabel'"()
    {
        when:
        Priority priority = Priority.parse( input )

        then:
        priority.rank() == expectedRank
        priority.label() == expectedLabel

        where:
        input || expectedRank | expectedLabel
        "P0"  || 0            | "P0"
        "p2"  || 2            | "P2"
        "0"   || 0            | "P0"
        " 4 " || 4            | "P4"
    }

    @Unroll
    def "Priority.parse rejects invalid input '#input'"()
    {
        when:
        Priority.parse( input )

        then:
        thrown( DomainValidationException )

        where:
        input << [ null, "", "  ", "P-1", "P10", "HIGH" ]
    }

    def "activePriorityTier ignores terminal tasks and returns minimum non-terminal rank"()
    {
        given:
        List<Task> tasks = [
                task( "t0", 0, TaskStatus.DONE ),
                task( "t1", 0, TaskStatus.CANCELLED ),
                task( "t2", 1, TaskStatus.IN_REVIEW ),
                task( "t3", 2, TaskStatus.TODO )
        ]

        expect:
        PriorityGatePolicy.activePriorityTier( tasks ) == Optional.of( Priority.ofRank( 1 ) )
    }

    def "assertGateOpen throws PriorityGateBlockedException listing higher-priority tasks including IN_REVIEW"()
    {
        given:
        List<Task> tasks = [
                task( "p0-review", 0, TaskStatus.IN_REVIEW ),
                task( "p1-todo", 1, TaskStatus.TODO )
        ]

        when:
        PriorityGatePolicy.assertGateOpen( "plan-1", "p1-todo", Priority.ofRank( 1 ), tasks )

        then:
        PriorityGateBlockedException ex = thrown()
        ex.activePriority() == Priority.ofRank( 0 )
        ex.blockingTasks()*.id() == [ "p0-review" ]
    }

    def "findNextClaimableTask never crosses into lower priority tiers when active tier has no matching work"()
    {
        given:
        List<Task> tasks = [
                task( "p0-in-review", 0, TaskStatus.IN_REVIEW ),
                task( "p1-todo", 1, TaskStatus.TODO )
        ]

        expect:
        PriorityGatePolicy.findNextClaimableTask( AgentRole.CODER, tasks ).isEmpty()
        PriorityGatePolicy.findNextClaimableTask( AgentRole.REVIEWER, tasks ).get().id() == "p0-in-review"
    }

    def "tasksToPreempt selects only lower-priority IN_PROGRESS tasks and preserves IN_REVIEW tasks"()
    {
        given:
        List<Task> tasks = [
                task( "p0-running", 0, TaskStatus.IN_PROGRESS ),
                task( "p1-running", 1, TaskStatus.IN_PROGRESS ),
                task( "p1-review", 1, TaskStatus.IN_REVIEW ),
                task( "p2-running", 2, TaskStatus.IN_PROGRESS )
        ]

        when:
        List<Task> preempted = PriorityGatePolicy.tasksToPreempt( Priority.ofRank( 0 ), tasks )

        then:
        preempted*.id() == [ "p1-running", "p2-running" ]
    }

    def "tasksToAutoUnblock restores only PREEMPTED_BY_HIGHER_PRIORITY tasks in the newly active tier"()
    {
        given:
        List<Task> tasks = [
                task( "p0-done", 0, TaskStatus.DONE ),
                task( "p1-preempted", 1, TaskStatus.BLOCKED, BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY ),
                task( "p1-manual", 1, TaskStatus.BLOCKED, BlockedReason.MANUAL ),
                task( "p2-preempted", 2, TaskStatus.BLOCKED, BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
        ]

        when:
        List<Task> restored = PriorityGatePolicy.tasksToAutoUnblock( tasks )

        then:
        restored*.id() == [ "p1-preempted" ]
    }

    def "buildPlanSnapshot dynamically builds configured number of priority lanes with accurate lock state"()
    {
        given:
        OverviewPlan plan = new OverviewPlan( "plan-1", "proj-1", "Plan", "Summary", PlanStatus.ACTIVE, 5, true, T0, T0 )
        TeamConfig team = new TeamConfig( "claude-opus-4", [ "claude-sonnet-4" ], [ "gemini-2.5-pro" ], false )
        List<Task> tasks = [
                task( "p0-done", 0, TaskStatus.DONE ),
                task( "p1-open", 1, TaskStatus.TODO ),
                task( "p4-low", 4, TaskStatus.TODO )
        ]

        when:
        PlanSnapshot snapshot = PriorityGatePolicy.buildPlanSnapshot( plan, team, tasks )

        then:
        snapshot.tiers().size() == 5
        snapshot.activePriorityTier() == "P1"
        !snapshot.tiers()[ 0 ].locked()
        !snapshot.tiers()[ 1 ].locked()
        snapshot.tiers()[ 1 ].active()
        snapshot.tiers()[ 2 ].locked()
        snapshot.tiers()[ 2 ].lockedByPriority() == "P1"
        snapshot.tiers()[ 4 ].locked()
        snapshot.tiers()[ 4 ].blockingTasks()*.id() == [ "p1-open" ]
    }

    private static Task task(
            final String id,
            final int rank,
            final TaskStatus status,
            final BlockedReason blockedReason = BlockedReason.NONE )
    {
        return new Task(
                id,
                "plan-1",
                "Task " + id,
                "",
                Priority.ofRank( rank ),
                status,
                blockedReason,
                0,
                null,
                null,
                null,
                null,
                "",
                1,
                T0,
                T0,
                status.isTerminal() ? T0 : null )
    }
}
