package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintNotActiveException
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.Task
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ProjectService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class BlueprintLifecycleSpec extends Specification
{
    @TempDir
    Path tempDir

    SqliteTestHarness harness

    def setup()
    {
        harness = new SqliteTestHarness( tempDir )
    }

    def "new blueprints start in DRAFT, allow Orchestrator planning, block Coders until approved, and support pause/resume/archive"()
    {
        given:
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Lifecycle Project",
                "",
                "claude-opus-4",
                [ "claude-sonnet-4" ],
                [ "gemini-2.5-pro" ],
                "Milestone 1",
                "Draft blueprint summary",
                3 )
        BlueprintId blueprintId = created.defaultBlueprint().id()

        expect: "default blueprint starts in DRAFT"
        created.defaultBlueprint().status() == BlueprintStatus.DRAFT

        when: "Orchestrator adds a P0 task during DRAFT"
        Task p0 = harness.taskWorkflowService.createTask(
                blueprintId, "orch-1", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Design schema", "", Priority.ofRank( 0 ) ).task()

        then:
        p0.title() == "Design schema"

        when: "Coder attempts to claim while blueprint is still DRAFT"
        harness.taskWorkflowService.claimNextTask( blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" )

        then:
        BlueprintNotActiveException draftEx = thrown()
        draftEx.currentStatus() == BlueprintStatus.DRAFT

        when: "Human approves the blueprint"
        harness.blueprintService.approveBlueprint( blueprintId )
        Task claimed = harness.taskWorkflowService.claimNextTask(
                blueprintId, "coder-1", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()

        then:
        claimed.id() == p0.id()

        when: "Human pauses the blueprint"
        harness.blueprintService.pauseBlueprint( blueprintId )
        harness.taskWorkflowService.reportProgress( p0.id(), "coder-1", "claude-sonnet-4", claimed.claimId(), 50, "Halfway" )

        then: "agent progress is blocked while paused"
        BlueprintNotActiveException pausedEx = thrown()
        pausedEx.currentStatus() == BlueprintStatus.PAUSED

        and: "Orchestrator can still add urgent tasks while paused"
        harness.taskWorkflowService.createTask(
                blueprintId, "orch-1", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Second P0 task", "", Priority.ofRank( 0 ) ).task() != null

        when: "Human resumes the blueprint"
        harness.blueprintService.resumeBlueprint( blueprintId )
        Task progressed = harness.taskWorkflowService.reportProgress(
                p0.id(), "coder-1", "claude-sonnet-4", claimed.claimId(), 50, "Resumed progress" )

        then:
        progressed.progressPercent() == 50

        when: "Human archives the blueprint"
        harness.blueprintService.archiveBlueprint( blueprintId )
        harness.taskWorkflowService.createTask(
                blueprintId, "orch-1", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Late task", "", Priority.ofRank( 0 ) )

        then:
        BlueprintNotActiveException archivedEx = thrown()
        archivedEx.currentStatus() == BlueprintStatus.ARCHIVED
    }
}
