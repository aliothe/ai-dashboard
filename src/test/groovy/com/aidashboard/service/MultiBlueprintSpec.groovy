package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintNotActiveException
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.BlueprintSummary
import se.acme.aidashboard.domain.BlueprintTeamConfig
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.InvalidTaskTransitionException
import se.acme.aidashboard.domain.ModelTelemetry
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.domain.ProjectSummary
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskEvent
import se.acme.aidashboard.domain.UnauthorizedModelRoleException
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ProjectService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class MultiBlueprintSpec extends Specification
{
    @TempDir
    Path tempDir

    SqliteTestHarness harness
    ProjectId projectId
    Blueprint engineBlueprint

    def setup()
    {
        harness = new SqliteTestHarness( tempDir )
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Pinball Kit",
                "Engine and Editor blueprints in one project",
                "claude-opus-4",
                [ "claude-sonnet-4", "qwen2.5-coder-32b" ],
                [ "gemini-2.5-pro", "gpt-5" ],
                "Engine Blueprint",
                "Core simulation and physics",
                3,
                true )
        projectId = created.project().id()
        engineBlueprint = created.defaultBlueprint()
    }

    def "a worker cannot change to a different eligible model during a claim"()
    {
        given:
        def workflow = harness.taskWorkflowService
        def id = workflow.createTask( engineBlueprint.id(), "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Stable model", "", Priority.ofRank( 0 ) ).task().id()
        Task claim = workflow.startTask( id, "coder", "claude-sonnet-4" )

        when:
        workflow.submitForReview( id, "coder", "qwen2.5-coder-32b", claim.claimId(), "Changed model" )

        then:
        thrown( InvalidTaskTransitionException )
        workflow.submitForReview( id, "coder", "claude-sonnet-4", claim.claimId(), "Original model" ).coderAgent() == "coder"
    }

    def "sibling blueprints maintain isolated priority gates, independent progress summaries, and accurate project rollups"()
    {
        given: "a second active blueprint (Editor) with its own priority levels and reviewer override"
        Blueprint editorBlueprint = harness.blueprintService.createBlueprint(
                projectId,
                "Editor Blueprint",
                "Visual table editor",
                4,
                null,
                null,
                [ "gpt-5" ],
                true )

        Task engineP0 = harness.taskWorkflowService.createTask(
                engineBlueprint.id(), "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build physics solver", "", Priority.ofRank( 0 ) ).task()
        Task editorP1 = harness.taskWorkflowService.createTask(
                editorBlueprint.id(), "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Build toolbar", "", Priority.ofRank( 1 ) ).task()

        when: "coder claims work on Editor while Engine still has an open P0 task"
        Task claimedEditor = harness.taskWorkflowService.claimNextTask(
                editorBlueprint.id(), "coder-ed", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()

        then: "Engine's P0 task does NOT block Editor's P1 task"
        claimedEditor.id() == editorP1.id()

        when: "Engine P0 is completed and approved while Editor still has open P1 work"
        Task engineP0Claim = harness.taskWorkflowService.startTask( engineP0.id(), "coder-eng", "qwen2.5-coder-32b" )
        harness.taskWorkflowService.submitForReview( engineP0.id(), "coder-eng", "qwen2.5-coder-32b", engineP0Claim.claimId(), "Done" )
        Task engineReviewClaim = harness.taskWorkflowService.claimNextTask(
                engineBlueprint.id(), "rev-eng", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        harness.taskWorkflowService.approveTask( engineP0.id(), "rev-eng", "gemini-2.5-pro", engineReviewClaim.claimId(), "LGTM" )

        ProjectSummary projectSummary = harness.projectService.listProjectSummaries().first()
        List<BlueprintSummary> bpSummaries = harness.blueprintService.listBlueprintSummaries( projectId )

        then: "project summary reflects both blueprints and Editor's active P1 tier"
        projectSummary.blueprintCount() == 2
        projectSummary.blueprints().size() == 2
        projectSummary.defaultBlueprintId() == engineBlueprint.id()
        projectSummary.activePriorityTier() == "P1"
        projectSummary.totalTasks() == 2
        projectSummary.completedTasks() == 1
        projectSummary.completionPercent() == 50

        bpSummaries.size() == 2
        BlueprintSummary engSummary = bpSummaries.find { it.blueprint().id() == engineBlueprint.id() }
        BlueprintSummary edSummary = bpSummaries.find { it.blueprint().id() == editorBlueprint.id() }
        engSummary.activePriorityTier() == null
        engSummary.completionPercent() == 100
        !engSummary.blueprintOverrideApplied()
        edSummary.activePriorityTier() == "P1"
        edSummary.completionPercent() == 0
        edSummary.blueprintOverrideApplied()
    }

    def "default blueprint switching, archiving default auto-promotion, complete, and unarchive maintain single default invariant"()
    {
        given: "two additional blueprints under the same project"
        Blueprint editor = harness.blueprintService.createBlueprint(
                projectId, "Editor", "", 3, null, null, null, true )
        Blueprint cli = harness.blueprintService.createBlueprint(
                projectId, "CLI Tools", "", 3, null, null, null, false )

        when: "switching default to Editor"
        Blueprint newDefault = harness.blueprintService.setDefaultBlueprint( editor.id() )
        List<Blueprint> afterSwitch = harness.blueprintService.listBlueprints( projectId )

        then: "only Editor is marked default and appears first"
        newDefault.defaultBlueprint()
        afterSwitch.count { it.defaultBlueprint() } == 1
        afterSwitch.first().id() == editor.id()

        when: "archiving the current default blueprint (Editor)"
        Blueprint archived = harness.blueprintService.archiveBlueprint( editor.id() )
        List<Blueprint> afterArchive = harness.blueprintService.listBlueprints( projectId )

        then: "Editor loses default flag and oldest non-archived sibling (Engine) is promoted"
        archived.status() == BlueprintStatus.ARCHIVED
        !archived.defaultBlueprint()
        afterArchive.count { it.defaultBlueprint() } == 1
        afterArchive.first().id() == engineBlueprint.id()

        when: "attempting to set an ARCHIVED blueprint as default"
        harness.blueprintService.setDefaultBlueprint( editor.id() )

        then:
        thrown( DomainValidationException )

        when: "unarchiving Editor returns it to DRAFT without stealing default"
        Blueprint unarchived = harness.blueprintService.unarchiveBlueprint( editor.id() )

        then:
        unarchived.status() == BlueprintStatus.DRAFT
        !unarchived.defaultBlueprint()

        when: "creating a blueprint with setAsDefault=true switches default atomically"
        Blueprint docs = harness.blueprintService.createBlueprint(
                projectId, "Docs", "", 2, null, null, null, false, true )

        then:
        docs.defaultBlueprint()
        harness.blueprintService.listBlueprints( projectId ).count { it.defaultBlueprint() } == 1
        harness.blueprintService.listBlueprints( projectId ).first().id() == docs.id()

        when: "marking active Engine blueprint COMPLETED"
        Blueprint completed = harness.blueprintService.completeBlueprint( engineBlueprint.id() )

        then:
        completed.status() == BlueprintStatus.COMPLETED

        when: "attempting to complete a DRAFT blueprint"
        harness.blueprintService.completeBlueprint( cli.id() )

        then:
        thrown( InvalidTaskTransitionException )
    }

    def "updateBlueprintByAgent enforces Orchestrator authorization and preserves DRAFT status"()
    {
        given:
        Blueprint draftBp = harness.blueprintService.createBlueprint(
                projectId, "Draft Spec", "Initial", 3, null, null, null, false )

        when: "non-orchestrator model tries to update blueprint"
        harness.blueprintService.updateBlueprintByAgent(
                draftBp.id(), "coder-1", "claude-sonnet-4", "Hijacked", null, null )

        then:
        thrown( UnauthorizedModelRoleException )

        when: "authorized orchestrator updates title, summary, and priority levels"
        Blueprint updated = harness.blueprintService.updateBlueprintByAgent(
                draftBp.id(), "orch-1", "claude-opus-4", "Editor v2", "Refined spec", 5 )

        then: "metadata updates while DRAFT status stays intact for human approval"
        updated.title() == "Editor v2"
        updated.summaryMarkdown() == "Refined spec"
        updated.priorityLevels() == 5
        updated.status() == BlueprintStatus.DRAFT

        when: "blueprint is archived and orchestrator tries to edit it"
        harness.blueprintService.archiveBlueprint( draftBp.id() )
        harness.blueprintService.updateBlueprintByAgent(
                draftBp.id(), "orch-1", "claude-opus-4", "Late edit", null, null )

        then:
        thrown( BlueprintNotActiveException )
    }

    def "team details, model telemetry, and recent activity support per-blueprint scoping"()
    {
        given:
        Blueprint editor = harness.blueprintService.createBlueprint(
                projectId, "Editor", "", 3, null, [ "qwen2.5-coder-32b" ], [ "gpt-5" ], true )

        Task engTask = harness.taskWorkflowService.createTask(
                engineBlueprint.id(), "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Engine task", "", Priority.ofRank( 0 ) ).task()
        Task edTask = harness.taskWorkflowService.createTask(
                editor.id(), "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                "Editor task", "", Priority.ofRank( 0 ) ).task()

        Task engTaskClaim = harness.taskWorkflowService.startTask( engTask.id(), "c1", "claude-sonnet-4" )
        harness.taskWorkflowService.submitForReview( engTask.id(), "c1", "claude-sonnet-4", engTaskClaim.claimId(), "Engine ready" )
        Task r1Claim = harness.taskWorkflowService.claimNextTask(
                engineBlueprint.id(), "r1", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()
        harness.taskWorkflowService.approveTask( engTask.id(), "r1", "gemini-2.5-pro", r1Claim.claimId(), "Approved" )

        Task edTaskClaim = harness.taskWorkflowService.startTask( edTask.id(), "c2", "qwen2.5-coder-32b" )
        harness.taskWorkflowService.submitForReview( edTask.id(), "c2", "qwen2.5-coder-32b", edTaskClaim.claimId(), "Editor ready" )
        Task r2Claim = harness.taskWorkflowService.claimNextTask(
                editor.id(), "r2", AgentRole.REVIEWER, "gpt-5" ).orElseThrow()
        harness.taskWorkflowService.approveTask( edTask.id(), "r2", "gpt-5", r2Claim.claimId(), "Approved" )

        when: "fetching BlueprintTeamConfig for Editor"
        BlueprintTeamConfig teamDetails = harness.teamConfigService.getBlueprintTeamDetails( editor.id() )

        then: "explicit overrides and inherited orchestrator are clearly separated"
        teamDetails.orchestratorOverride() == null
        teamDetails.coderOverrides() == [ "qwen2.5-coder-32b" ]
        teamDetails.reviewerOverrides() == [ "gpt-5" ]
        teamDetails.projectTeam().coderModelIds() == [ "claude-sonnet-4", "qwen2.5-coder-32b" ]
        teamDetails.effectiveTeam().coderModelIds() == [ "qwen2.5-coder-32b" ]

        when: "fetching telemetry scoped to Engine vs Editor vs Project"
        List<ModelTelemetry> engineTelemetry = harness.modelTelemetryService.getBlueprintTelemetry( engineBlueprint.id() )
        List<ModelTelemetry> editorTelemetry = harness.modelTelemetryService.getBlueprintTelemetry( editor.id() )
        List<ModelTelemetry> projectTelemetry = harness.modelTelemetryService.getProjectTelemetry( projectId )

        then:
        engineTelemetry*.modelId().toSet() == [ "claude-sonnet-4", "gemini-2.5-pro" ].toSet()
        editorTelemetry*.modelId().toSet() == [ "qwen2.5-coder-32b", "gpt-5" ].toSet()
        projectTelemetry*.modelId().toSet() == [ "claude-sonnet-4", "gemini-2.5-pro", "qwen2.5-coder-32b", "gpt-5" ].toSet()

        when: "fetching recent events scoped to Editor vs Project"
        List<TaskEvent> editorEvents = harness.taskWorkflowService.getRecentEventsByBlueprint( editor.id(), 20 )
        List<TaskEvent> projectEvents = harness.taskWorkflowService.getRecentEventsByProject( projectId, 20 )

        then:
        !editorEvents.isEmpty()
        editorEvents.every { it.taskId() == edTask.id() }
        projectEvents*.taskId().toSet() == [ engTask.id(), edTask.id() ].toSet()
    }
}
