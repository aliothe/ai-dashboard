package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.PriorityGateBlockedException
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskStatus
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ProjectService
import se.acme.aidashboard.service.TaskWorkflowService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class PriorityGateAndPreemptionSpec extends Specification
{
    @TempDir
    Path tempDir

    SqliteTestHarness harness
    BlueprintId blueprintId

    def setup()
    {
        harness = new SqliteTestHarness( tempDir )
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Dashboard Core",
                "Core implementation",
                "claude-opus-4",
                [ "claude-sonnet-4" ],
                [ "gemini-2.5-pro" ],
                "Phase 1",
                "Initial milestone",
                null,
                true )
        blueprintId = created.defaultBlueprint().id()
    }

    def "default blueprint uses 3 priority levels and rejects out-of-range priorities or shrinking below existing tasks"()
    {
        expect:
        harness.blueprintService.getBlueprintSnapshot( blueprintId ).blueprint().priorityLevels() == 3

        when:
        harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Too low", "", Priority.ofRank( 3 ) )

        then:
        thrown( DomainValidationException )

        when:
        harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P2 task", "", Priority.ofRank( 2 ) )
        harness.blueprintService.updateBlueprint( blueprintId, null, null, null, 2 )

        then:
        thrown( DomainValidationException )
    }

    def "lower priority tier stays locked until higher tier is coded AND approved by a configured reviewer"()
    {
        given:
        Task p0 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build schema", "", Priority.ofRank( 0 ) ).task()
        Task p1 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build UI", "", Priority.ofRank( 1 ) ).task()

        when: "coder attempts to start P1 while P0 is TODO"
        harness.taskWorkflowService.startTask( p1.id(), "coder-1", "claude-sonnet-4" )

        then:
        PriorityGateBlockedException blocked = thrown()
        blocked.blockingTasks()*.id() == [ p0.id() ]

        when: "coder claims P0, reports progress, and submits for review"
        Task claimedP0 = harness.taskWorkflowService.claimNextTask(
                blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()
        harness.taskWorkflowService.reportProgress( claimedP0.id(), "coder-1", "claude-sonnet-4", 60, "Migration written" )
        Task inReviewP0 = harness.taskWorkflowService.submitForReview( claimedP0.id(), "coder-1", "claude-sonnet-4", "Ready" )

        then: "P1 is STILL locked while P0 is IN_REVIEW"
        inReviewP0.status() == TaskStatus.IN_REVIEW
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" ).isEmpty()

        when: "reviewer requests changes on P0"
        harness.taskWorkflowService.claimNextTask( blueprintId, "rev-1", AgentRole.REVIEWER, "gemini-2.5-pro" )
        Task rejected = harness.taskWorkflowService.requestChanges(
                p0.id(), "rev-1", "gemini-2.5-pro", "Add index on task_event" )

        then: "P0 returns to TODO and P1 remains locked"
        rejected.status() == TaskStatus.TODO
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" )
                .orElseThrow().id() == p0.id()

        when: "coder resubmits P0 and reviewer approves it"
        harness.taskWorkflowService.submitForReview( p0.id(), "coder-1", "claude-sonnet-4", "Index added" )
        harness.events.clear()
        TaskWorkflowService.TerminalTransitionResult approved = harness.taskWorkflowService.approveTask(
                p0.id(), "rev-1", "gemini-2.5-pro", "Looks good" )

        then: "P1 unlocks and tier.unlocked SSE event is emitted after commit"
        approved.task().status() == TaskStatus.DONE
        approved.unlockedPriorityTier() == "P1"
        harness.events.published.any { it.type() == "tier.unlocked" }

        and: "coder can now claim P1"
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" )
                .orElseThrow().id() == p1.id()
    }

    def "inserting a P0 task preempts running P1 tasks to BLOCKED and returns them to TODO after P0 is approved"()
    {
        given: "two P1 tasks (one running, one manually blocked) and one P1 task already in review"
        Task p1Running = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P1 active work", "", Priority.ofRank( 1 ) ).task()
        Task p1Manual = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P1 waiting on external API", "", Priority.ofRank( 1 ) ).task()
        Task p1InReview = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P1 ready for review", "", Priority.ofRank( 1 ) ).task()

        harness.taskWorkflowService.startTask( p1Running.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.blockTask( p1Manual.id(), "coder-1", AgentRole.CODER, "claude-sonnet-4", "Waiting on spec" )
        harness.taskWorkflowService.startTask( p1InReview.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview( p1InReview.id(), "coder-1", "claude-sonnet-4", "Submitted" )

        when: "an urgent P0 task is inserted"
        TaskWorkflowService.CreateTaskResult urgentResult = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Urgent security fix", "", Priority.ofRank( 0 ) )

        then: "running P1 task moves to BLOCKED (PREEMPTED_BY_HIGHER_PRIORITY) while IN_REVIEW P1 stays preserved"
        urgentResult.preemptedTasks()*.id() == [ p1Running.id() ]
        urgentResult.preemptedTasks()[ 0 ].status() == TaskStatus.BLOCKED
        urgentResult.preemptedTasks()[ 0 ].blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY

        when: "coder tries to report progress on the preempted P1 task"
        harness.taskWorkflowService.reportProgress( p1Running.id(), "coder-1", "claude-sonnet-4", 80, "Still coding" )

        then:
        thrown( PriorityGateBlockedException )

        when: "reviewer tries to approve the P1 IN_REVIEW task while P0 is still open"
        harness.taskWorkflowService.approveTask( p1InReview.id(), "rev-1", "gemini-2.5-pro", "Approve anyway" )

        then:
        thrown( PriorityGateBlockedException )

        when: "the urgent P0 task is coded and approved"
        harness.taskWorkflowService.startTask( urgentResult.task().id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview( urgentResult.task().id(), "coder-1", "claude-sonnet-4", "Patched" )
        TaskWorkflowService.TerminalTransitionResult doneP0 = harness.taskWorkflowService.approveTask(
                urgentResult.task().id(), "rev-1", "gemini-2.5-pro", "Verified" )

        then: "preempted P1 task automatically returns to TODO while manual blocked P1 stays BLOCKED"
        doneP0.unlockedPriorityTier() == "P1"
        doneP0.autoUnblockedTasks()*.id() == [ p1Running.id() ]
        doneP0.autoUnblockedTasks()[ 0 ].status() == TaskStatus.TODO
        doneP0.autoUnblockedTasks()[ 0 ].blockedReason() == BlockedReason.NONE

        and: "manual blocked task was not touched"
        Task manualReloaded = harness.blueprintService.getBlueprintSnapshot( blueprintId ).tiers()[ 1 ].tasks()
                .find { it.id() == p1Manual.id() }
        manualReloaded.status() == TaskStatus.BLOCKED
        manualReloaded.blockedReason() == BlockedReason.MANUAL
    }
}
