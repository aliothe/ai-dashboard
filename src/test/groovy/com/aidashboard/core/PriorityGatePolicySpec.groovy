package com.aidashboard.core

import se.acme.aidashboard.core.PriorityGatePolicy
import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintSnapshot
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.PriorityGateBlockedException
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskId
import se.acme.aidashboard.domain.TaskStatus
import se.acme.aidashboard.domain.TeamConfig
import spock.lang.Specification
import spock.lang.Unroll

import java.time.Instant

class PriorityGatePolicySpec extends Specification
{
    private static final Instant T0 = Instant.parse( "2026-12-11T10:00:00Z" )
    private static final ProjectId PROJ_ID = ProjectId.random()
    private static final BlueprintId BLUEPRINT_ID = BlueprintId.random()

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

    def "typed UUID IDs round-trip cleanly and reject malformed strings"()
    {
        given:
        TaskId taskId = TaskId.random()
        BlueprintId blueprintId = BlueprintId.random()
        ProjectId projectId = ProjectId.random()

        expect:
        TaskId.parse( taskId.toString() ) == taskId
        BlueprintId.parse( blueprintId.toString() ) == blueprintId
        ProjectId.parse( projectId.toString() ) == projectId

        when:
        TaskId.parse( "not-a-uuid" )

        then:
        thrown( DomainValidationException )
    }

    def "activePriorityTier ignores terminal tasks and returns minimum non-terminal rank"()
    {
        given:
        List<Task> tasks = [
                task( 0, TaskStatus.DONE ),
                task( 0, TaskStatus.CANCELLED ),
                task( 1, TaskStatus.IN_REVIEW ),
                task( 2, TaskStatus.TODO )
        ]

        expect:
        PriorityGatePolicy.activePriorityTier( tasks ) == Optional.of( Priority.ofRank( 1 ) )
    }

    def "assertGateOpen throws PriorityGateBlockedException listing higher-priority tasks including IN_REVIEW"()
    {
        given:
        Task p0Review = task( 0, TaskStatus.IN_REVIEW )
        Task p1Todo = task( 1, TaskStatus.TODO )

        when:
        PriorityGatePolicy.assertGateOpen( BLUEPRINT_ID, p1Todo.id(), Priority.ofRank( 1 ), [ p0Review, p1Todo ] )

        then:
        PriorityGateBlockedException ex = thrown()
        ex.activePriority() == Priority.ofRank( 0 )
        ex.blockingTasks()*.id() == [ p0Review.id() ]
    }

    def "findNextClaimableTask never crosses into lower priority tiers when active tier has no matching work"()
    {
        given:
        Task p0Review = task( 0, TaskStatus.IN_REVIEW )
        Task p1Todo = task( 1, TaskStatus.TODO )

        expect:
        PriorityGatePolicy.findNextClaimableTask( AgentRole.CODER, [ p0Review, p1Todo ] ).isEmpty()
        PriorityGatePolicy.findNextClaimableTask( AgentRole.REVIEWER, [ p0Review, p1Todo ] ).get().id() == p0Review.id()
    }

    def "tasksToPreempt selects only lower-priority IN_PROGRESS tasks and preserves IN_REVIEW tasks"()
    {
        given:
        Task p0Running = task( 0, TaskStatus.IN_PROGRESS )
        Task p1Running = task( 1, TaskStatus.IN_PROGRESS )
        Task p1Review = task( 1, TaskStatus.IN_REVIEW )
        Task p2Running = task( 2, TaskStatus.IN_PROGRESS )

        when:
        List<Task> preempted = PriorityGatePolicy.tasksToPreempt(
                Priority.ofRank( 0 ), [ p0Running, p1Running, p1Review, p2Running ] )

        then:
        preempted*.id().toSet() == [ p1Running.id(), p2Running.id() ].toSet()
    }

    def "tasksToAutoUnblock restores only PREEMPTED_BY_HIGHER_PRIORITY tasks in the newly active tier"()
    {
        given:
        Task p0Done = task( 0, TaskStatus.DONE )
        Task p1Preempted = task( 1, TaskStatus.BLOCKED, BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
        Task p1Manual = task( 1, TaskStatus.BLOCKED, BlockedReason.MANUAL )
        Task p2Preempted = task( 2, TaskStatus.BLOCKED, BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )

        when:
        List<Task> restored = PriorityGatePolicy.tasksToAutoUnblock( [ p0Done, p1Preempted, p1Manual, p2Preempted ] )

        then:
        restored*.id() == [ p1Preempted.id() ]
    }

    def "buildBlueprintSnapshot dynamically builds configured number of priority lanes with accurate lock state"()
    {
        given:
        Blueprint blueprint = new Blueprint( BLUEPRINT_ID, PROJ_ID, "Blueprint", "Summary", BlueprintStatus.ACTIVE, 5, true, T0, T0 )
        TeamConfig team = new TeamConfig( "claude-opus-4", [ "claude-sonnet-4" ], [ "gemini-2.5-pro" ], false )
        Task p0Done = task( 0, TaskStatus.DONE )
        Task p1Open = task( 1, TaskStatus.TODO )
        Task p4Low = task( 4, TaskStatus.TODO )

        when:
        BlueprintSnapshot snapshot = PriorityGatePolicy.buildBlueprintSnapshot( blueprint, team, [ p0Done, p1Open, p4Low ] )

        then:
        snapshot.tiers().size() == 5
        snapshot.activePriorityTier() == "P1"
        !snapshot.tiers()[ 0 ].locked()
        !snapshot.tiers()[ 1 ].locked()
        snapshot.tiers()[ 1 ].active()
        snapshot.tiers()[ 2 ].locked()
        snapshot.tiers()[ 2 ].lockedByPriority() == "P1"
        snapshot.tiers()[ 4 ].locked()
        snapshot.tiers()[ 4 ].blockingTasks()*.id() == [ p1Open.id() ]
    }

    private static Task task(
            final int rank,
            final TaskStatus status,
            final BlockedReason blockedReason = BlockedReason.NONE )
    {
        TaskId id = TaskId.random()
        return new Task(
                id,
                BLUEPRINT_ID,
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
