package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskEvidence
import se.acme.aidashboard.domain.TaskEvent
import se.acme.aidashboard.domain.TaskStatus
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ProjectService
import se.acme.aidashboard.service.TaskWorkflowService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class HumanInterventionSpec extends Specification
{
    @TempDir
    Path tempDir

    SqliteTestHarness harness
    BlueprintId blueprintId

    def setup()
    {
        harness = new SqliteTestHarness( tempDir )
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Intervention Project",
                "",
                "claude-opus-4",
                [ "claude-sonnet-4" ],
                [ "gemini-2.5-pro" ],
                "Blueprint",
                "",
                3,
                true )
        blueprintId = created.defaultBlueprint().id()
    }

    def "promoting a P2 task to P0 preempts running P1 work, and demoting it back unlocks P1 and auto-unblocks"()
    {
        given:
        Task p1 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P1 work", "", Priority.ofRank( 1 ) ).task()
        Task p2 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "P2 work", "", Priority.ofRank( 2 ) ).task()
        harness.taskWorkflowService.startTask( p1.id(), "coder-1", "claude-sonnet-4" )

        when: "human promotes P2 to P0"
        TaskWorkflowService.UpdateTaskResult promoted = harness.taskWorkflowService.updateTask(
                p2.id(), "local-user", null, null, "Urgent P0 work", "Escalated", Priority.ofRank( 0 ) )

        then:
        promoted.task().priority() == Priority.ofRank( 0 )
        promoted.preemptedTasks()*.id() == [ p1.id() ]
        promoted.preemptedTasks()[ 0 ].status() == TaskStatus.BLOCKED
        promoted.preemptedTasks()[ 0 ].blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY

        when: "human demotes that task back to P2"
        TaskWorkflowService.UpdateTaskResult demoted = harness.taskWorkflowService.updateTask(
                p2.id(), "local-user", null, null, null, null, Priority.ofRank( 2 ) )

        then: "P1 unlocks and preempted P1 task returns to TODO"
        demoted.unlockedPriorityTier() == "P1"
        demoted.autoUnblockedTasks()*.id() == [ p1.id() ]
        demoted.autoUnblockedTasks()[ 0 ].status() == TaskStatus.TODO
    }

    def "human guidance comments, claim release, and human review override work cleanly"()
    {
        given:
        Task p0 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build parser", "", Priority.ofRank( 0 ) ).task()
        Task p1 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build formatter", "", Priority.ofRank( 1 ) ).task()

        when: "human posts guidance comment"
        Task commented = harness.taskWorkflowService.addHumanComment( p0.id(), "local-user", "Use strict UTF-8 decoding" )
        List<TaskEvent> events = harness.taskWorkflowService.getTaskEvents( p0.id() )

        then:
        commented.latestNote() == "Use strict UTF-8 decoding"
        events.any { it.eventType() == "HUMAN_GUIDANCE" && it.message() == "Use strict UTF-8 decoding" }

        when: "coder claims and progresses, then human releases the crashed claim"
        Task coderClaim = harness.taskWorkflowService.startTask( p0.id(), "coder-1", "claude-sonnet-4" )
        harness.taskWorkflowService.reportProgress( p0.id(), "coder-1", "claude-sonnet-4", coderClaim.claimId(), 40, "Tokenizer done" )
        Task releasedCoder = harness.taskWorkflowService.releaseClaim( p0.id(), "local-user", "Coder crashed" )

        then: "task returns to TODO without losing progress percentage"
        releasedCoder.status() == TaskStatus.TODO
        releasedCoder.coderAgent() == null
        releasedCoder.progressPercent() == 40

        when: "another coder finishes and submits for review, reviewer claims, human releases reviewer claim, then human requests changes"
        Task nextClaim = harness.taskWorkflowService.startTask( p0.id(), "coder-2", "claude-sonnet-4" )
        TaskEvidence evidence = new TaskEvidence( "main", [ "Parser.java" ], "./gradlew test", "Passed", "" )
        harness.taskWorkflowService.submitForReview(
                p0.id(), "coder-2", "claude-sonnet-4", nextClaim.claimId(), "Done", evidence )
        harness.taskWorkflowService.claimNextTask( blueprintId, "rev-1", AgentRole.REVIEWER, "gemini-2.5-pro" )
        Task releasedRev = harness.taskWorkflowService.releaseClaim( p0.id(), "local-user", "Reviewer timed out" )

        then:
        releasedRev.status() == TaskStatus.IN_REVIEW
        releasedRev.reviewerAgent() == null
        releasedRev.claimId() == null
        releasedRev.evidence() == evidence

        when: "human requests changes, coder resubmits, and human approves as reviewer"
        Task changes = harness.taskWorkflowService.requestChangesAsHuman( p0.id(), "local-user", "Handle empty input" )

        then:
        changes.status() == TaskStatus.TODO

        when:
        Task revisedClaim = harness.taskWorkflowService.startTask( p0.id(), "coder-2", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview(
                p0.id(), "coder-2", "claude-sonnet-4", revisedClaim.claimId(), "Empty input handled" )
        TaskWorkflowService.TerminalTransitionResult approved = harness.taskWorkflowService.approveTaskAsHuman(
                p0.id(), "local-user", "Verified locally" )

        then:
        approved.task().status() == TaskStatus.DONE
        approved.unlockedPriorityTier() == "P1"
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-2", AgentRole.CODER, "claude-sonnet-4" )
                .orElseThrow().id() == p1.id()
    }

    def "agent can flag a task as AWAITING_USER_INPUT, surfaces in project summary and attention, and user answer returns it to TODO"()
    {
        given:
        Task p0 = harness.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Choose database engine", "", Priority.ofRank( 0 ) ).task()
        Task coderClaim = harness.taskWorkflowService.startTask( p0.id(), "coder-1", "claude-sonnet-4" )

        when: "agent requests user input on the task"
        Task waiting = harness.taskWorkflowService.blockTask(
                p0.id(), "coder-1", AgentRole.CODER, "claude-sonnet-4",
                coderClaim.claimId(), BlockedReason.AWAITING_USER_INPUT, "Should we use SQLite WAL or PostgreSQL?" )

        then:
        waiting.status() == TaskStatus.BLOCKED
        waiting.blockedReason() == BlockedReason.AWAITING_USER_INPUT
        waiting.latestNote() == "Should we use SQLite WAL or PostgreSQL?"
        harness.blueprintService.getBlueprintSnapshot( blueprintId ).attention().awaitingUserInputTaskIds() == [ p0.id() ]
        harness.projectService.listProjectSummaries().first().awaitingUserInputCount() == 1

        when: "human answers the question"
        Task answered = harness.taskWorkflowService.unblockTaskManually( p0.id(), "local-user", "Use SQLite WAL" )
        List<TaskEvent> events = harness.taskWorkflowService.getTaskEvents( p0.id() )

        then:
        answered.status() == TaskStatus.TODO
        answered.blockedReason() == BlockedReason.NONE
        answered.latestNote() == "Use SQLite WAL"
        events.any { it.eventType() == "AWAITING_USER_INPUT" }
        events.any { it.eventType() == "USER_INPUT_PROVIDED" && it.message() == "Use SQLite WAL" }
        harness.projectService.listProjectSummaries().first().awaitingUserInputCount() == 0
    }
}
