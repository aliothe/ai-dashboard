package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintNotActiveException
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.InvalidTaskTransitionException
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
        harness.taskWorkflowService.reportProgress( claimedP0.id(), "coder-1", "claude-sonnet-4", claimedP0.claimId(), 60, "Migration written" )
        Task inReviewP0 = harness.taskWorkflowService.submitForReview( claimedP0.id(), "coder-1", "claude-sonnet-4", claimedP0.claimId(), "Ready" )

        then: "P1 is STILL locked while P0 is IN_REVIEW"
        inReviewP0.status() == TaskStatus.IN_REVIEW
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" ).isEmpty()

        when: "reviewer requests changes on P0"
        Task initialReview = harness.taskWorkflowService.claimNextTask(
                blueprintId, "rev-1", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        Task rejected = harness.taskWorkflowService.requestChanges(
                p0.id(), "rev-1", "gemini-2.5-pro", initialReview.claimId(), "Add index on task_event" )

        then: "P0 returns to TODO and P1 remains locked"
        rejected.status() == TaskStatus.TODO

        when: "coder resubmits P0 and reviewer approves it"
        Task revisedClaim = harness.taskWorkflowService.claimNextTask(
                blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()
        harness.taskWorkflowService.submitForReview(
                p0.id(), "coder-1", "claude-sonnet-4", revisedClaim.claimId(), "Index added" )
        Task revisedReview = harness.taskWorkflowService.claimNextTask(
                blueprintId, "rev-1", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        harness.events.clear()
        TaskWorkflowService.TerminalTransitionResult approved = harness.taskWorkflowService.approveTask(
                p0.id(), "rev-1", "gemini-2.5-pro", revisedReview.claimId(), "Looks good" )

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

        Task runningClaim = harness.taskWorkflowService.startTask( p1Running.id(), "coder-1", "claude-sonnet-4" )
        Task manualClaim = harness.taskWorkflowService.startTask( p1Manual.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.blockTask( p1Manual.id(), "coder-1", AgentRole.CODER, "claude-sonnet-4", manualClaim.claimId(), "Waiting on spec" )
        Task submittedClaim = harness.taskWorkflowService.startTask( p1InReview.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview( p1InReview.id(), "coder-1", "claude-sonnet-4", submittedClaim.claimId(), "Submitted" )

        when: "an urgent P0 task is inserted"
        TaskWorkflowService.CreateTaskResult urgentResult = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Urgent security fix", "", Priority.ofRank( 0 ) )

        then: "running P1 task moves to BLOCKED (PREEMPTED_BY_HIGHER_PRIORITY) while IN_REVIEW P1 stays preserved"
        urgentResult.preemptedTasks()*.id() == [ p1Running.id() ]
        urgentResult.preemptedTasks()[ 0 ].claimId() == null
        urgentResult.preemptedTasks()[ 0 ].status() == TaskStatus.BLOCKED
        urgentResult.preemptedTasks()[ 0 ].blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY

        when: "coder tries to report progress on the preempted P1 task"
        harness.taskWorkflowService.reportProgress( p1Running.id(), "coder-1", "claude-sonnet-4", runningClaim.claimId(), 80, "Still coding" )

        then:
        thrown( PriorityGateBlockedException )

        when: "reviewer tries to approve the P1 IN_REVIEW task while P0 is still open"
        harness.taskWorkflowService.approveTask( p1InReview.id(), "rev-1", "gemini-2.5-pro", null, "Approve anyway" )

        then:
        thrown( PriorityGateBlockedException )

        when: "the urgent P0 task is coded and approved"
        Task urgentClaim = harness.taskWorkflowService.startTask( urgentResult.task().id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview( urgentResult.task().id(), "coder-1", "claude-sonnet-4", urgentClaim.claimId(), "Patched" )
        Task urgentReview = harness.taskWorkflowService.claimNextTask(
                blueprintId, "rev-1", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        TaskWorkflowService.TerminalTransitionResult doneP0 = harness.taskWorkflowService.approveTask(
                urgentResult.task().id(), "rev-1", "gemini-2.5-pro", urgentReview.claimId(), "Verified" )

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

        when: "the same coder reclaims the preempted task"
        Task resumedClaim = harness.taskWorkflowService.startTask( p1Running.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.reportProgress(
                p1Running.id(), "coder-1", "claude-sonnet-4", runningClaim.claimId(), 80, "Stale progress" )

        then:
        thrown( InvalidTaskTransitionException )
        resumedClaim.claimId() != runningClaim.claimId()
        harness.taskWorkflowService.reportProgress(
                p1Running.id(), "coder-1", "claude-sonnet-4", resumedClaim.claimId(), 80, "Current progress" )
                .progressPercent() == 80
    }

    def "draft execution attempts leave task state, history, and published events unchanged"()
    {
        given:
        def workflow = harness.taskWorkflowService
        def blueprints = harness.blueprintService
        BlueprintId draftId = blueprints.createBlueprint(
                blueprints.getBlueprintSnapshot( blueprintId ).blueprint().projectId(),
                "Draft", "", 3, null, null, null, false ).id()
        Task task = workflow.createTask( draftId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Draft task", "", Priority.ofRank( 0 ) ).task()
        def before = blueprints.getBlueprintSnapshot( draftId ).tiers()
        def history = workflow.getTaskEvents( task.id() )
        harness.events.clear()

        when:
        workflow.startTask( task.id(), "coder", "claude-sonnet-4" )

        then:
        thrown( BlueprintNotActiveException )
        blueprints.getBlueprintSnapshot( draftId ).tiers() == before
        workflow.getTaskEvents( task.id() ) == history
        harness.events.published.isEmpty()

        when:
        workflow.claimNextTask( draftId, "coder", AgentRole.CODER, "claude-sonnet-4" )

        then:
        thrown( BlueprintNotActiveException )
        blueprints.getBlueprintSnapshot( draftId ).tiers() == before
        workflow.getTaskEvents( task.id() ) == history
        harness.events.published.isEmpty()

        when:
        blueprints.approveBlueprint( draftId )
        Task claimed = workflow.claimNextTask(
                draftId, "coder", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()

        then:
        claimed.id() == task.id()
        claimed.claimId() != null
        claimed.status() == TaskStatus.IN_PROGRESS
    }

    def "a released coder cannot update a replacement claim under the same agent and model"()
    {
        given:
        def workflow = harness.taskWorkflowService
        def id = workflow.createTask( blueprintId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Assignment", "", Priority.ofRank( 0 ) ).task().id()
        Task oldClaim = workflow.startTask( id, "coder", "claude-sonnet-4" )
        workflow.releaseClaim( id, "operator", "Restart" )
        Task newClaim = workflow.startTask( id, "coder", "claude-sonnet-4" )
        def snapshot = harness.blueprintService.getBlueprintSnapshot( blueprintId ).tiers()
        def before = workflow.getTaskEvents( id )
        harness.events.clear()

        when:
        workflow.reportProgress( id, "coder", "claude-sonnet-4", oldClaim.claimId(), 50, "Delayed" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        workflow.blockTask( id, "coder", AgentRole.CODER, "claude-sonnet-4", oldClaim.claimId(), "Wait" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        workflow.submitForReview( id, "coder", "claude-sonnet-4", oldClaim.claimId(), "Delayed" )

        then:
        thrown( InvalidTaskTransitionException )
        oldClaim.claimId() != newClaim.claimId()
        harness.blueprintService.getBlueprintSnapshot( blueprintId ).tiers() == snapshot
        workflow.getTaskEvents( id ) == before
        harness.events.published.isEmpty()
        workflow.submitForReview( id, "coder", "claude-sonnet-4", newClaim.claimId(), "Current" ).status() == TaskStatus.IN_REVIEW
    }

    def "review requires a distinct worker with a current review claim"()
    {
        given:
        def workflow = harness.taskWorkflowService
        def id = workflow.createTask( blueprintId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Review", "", Priority.ofRank( 0 ) ).task().id()
        Task coderClaim = workflow.startTask( id, "coder", "claude-sonnet-4" )
        workflow.submitForReview( id, "coder", "claude-sonnet-4", coderClaim.claimId(), "Ready" )

        def beforeReview = harness.blueprintService.getBlueprintSnapshot( blueprintId ).tiers()
        def beforeReviewHistory = workflow.getTaskEvents( id )
        harness.events.clear()

        when:
        workflow.approveTask( id, "reviewer", "gemini-2.5-pro", null, "No claim" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        workflow.claimNextTask( blueprintId, " coder ", AgentRole.REVIEWER, "gemini-2.5-pro" )

        then:
        thrown( InvalidTaskTransitionException )

        harness.blueprintService.getBlueprintSnapshot( blueprintId ).tiers() == beforeReview
        workflow.getTaskEvents( id ) == beforeReviewHistory
        harness.events.published.isEmpty()

        when:
        Task reviewClaim = workflow.claimNextTask(
                blueprintId, "reviewer", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        workflow.requestChanges( id, "other", "gemini-2.5-pro", reviewClaim.claimId(), "Wrong worker" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        workflow.releaseClaim( id, "operator", "Restart" )
        Task replacementReview = workflow.claimNextTask(
                blueprintId, "reviewer", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        workflow.approveTask( id, "reviewer", "gemini-2.5-pro", reviewClaim.claimId(), "Delayed verdict" )

        then:
        thrown( InvalidTaskTransitionException )
        replacementReview.claimId() != reviewClaim.claimId()
        workflow.approveTask( id, "reviewer", "gemini-2.5-pro", replacementReview.claimId(), "Current verdict" )
                .task().status() == TaskStatus.DONE
    }

    def "reviewer skips self-coded older task to claim an independent review task and can manually block it"()
    {
        given:
        def workflow = harness.taskWorkflowService
        def firstId = workflow.createTask( blueprintId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Coded by worker-1", "", Priority.ofRank( 0 ) ).task().id()
        def secondId = workflow.createTask( blueprintId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Coded by worker-2", "", Priority.ofRank( 0 ) ).task().id()

        Task firstCoderClaim = workflow.startTask( firstId, "worker-1", "claude-sonnet-4" )
        workflow.submitForReview( firstId, "worker-1", "claude-sonnet-4", firstCoderClaim.claimId(), "Done 1" )
        Task secondCoderClaim = workflow.startTask( secondId, "worker-2", "claude-sonnet-4" )
        workflow.submitForReview( secondId, "worker-2", "claude-sonnet-4", secondCoderClaim.claimId(), "Done 2" )

        when: "worker-1 claims a review while its own older task is ahead in the queue"
        Task reviewClaim = workflow.claimNextTask(
                blueprintId, "worker-1", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()

        then: "it skips its own task and claims worker-2's submission"
        reviewClaim.id() == secondId
        reviewClaim.reviewerAgent() == "worker-1"

        when: "the claiming reviewer blocks its active review with MANUAL reason"
        Task blocked = workflow.blockTask( secondId, "worker-1", AgentRole.REVIEWER, "gemini-2.5-pro",
                reviewClaim.claimId(), BlockedReason.MANUAL, "Environment broken" )

        then:
        blocked.status() == TaskStatus.BLOCKED
        blocked.blockedReason() == BlockedReason.MANUAL
        blocked.claimId() == null
    }
}
