package com.aidashboard.core

import se.acme.aidashboard.core.ProjectSummaryPolicy
import se.acme.aidashboard.core.TeamConfigPolicy
import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.BlueprintSummary
import se.acme.aidashboard.domain.BlueprintTeamConfig
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.Project
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.domain.ProjectStatus
import se.acme.aidashboard.domain.ProjectSummary
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskId
import se.acme.aidashboard.domain.TaskStatus
import se.acme.aidashboard.domain.TeamAssignment
import se.acme.aidashboard.domain.TeamConfig
import se.acme.aidashboard.domain.TeamScopeType
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class ProjectSummaryPolicySpec extends Specification
{
    private static final Instant T0 = Instant.parse( "2026-12-30T10:00:00Z" )
    private static final ProjectId PROJECT_ID = ProjectId.random()
    private static final Project PROJECT = new Project(
            PROJECT_ID, "Pinball Suite", "Engine and Editor", ProjectStatus.ACTIVE, T0, T0 )
    private static final TeamConfig PROJECT_TEAM = new TeamConfig(
            "claude-opus-4", [ "claude-sonnet-4" ], [ "gemini-2.5-pro" ], false )

    def "buildProjectSummary computes highest-urgency active tier and totals across non-archived blueprints only"()
    {
        given: "default Engine blueprint is completed, Editor blueprint has active P0 + awaiting user input, Legacy is archived"
        Blueprint engine = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Engine", "", BlueprintStatus.ACTIVE, 3, true, T0, T0 )
        Blueprint editor = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Editor", "", BlueprintStatus.ACTIVE, 4, false, T0.plusSeconds( 10 ), T0.plusSeconds( 10 ) )
        Blueprint legacy = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Legacy", "", BlueprintStatus.ARCHIVED, 3, false, T0.plusSeconds( 20 ), T0.plusSeconds( 20 ) )

        BlueprintSummary engineSummary = ProjectSummaryPolicy.buildBlueprintSummary(
                engine,
                [ task( engine.id(), 0, TaskStatus.DONE, BlockedReason.NONE ) ],
                [],
                false,
                T0.plusSeconds( 30 ),
                Duration.ofMinutes( 15 ) )
        BlueprintSummary editorSummary = ProjectSummaryPolicy.buildBlueprintSummary(
                editor,
                [
                        task( editor.id(), 0, TaskStatus.BLOCKED, BlockedReason.AWAITING_USER_INPUT ),
                        task( editor.id(), 1, TaskStatus.TODO, BlockedReason.NONE )
                ],
                [],
                true,
                T0.plusSeconds( 30 ),
                Duration.ofMinutes( 15 ) )
        BlueprintSummary legacySummary = ProjectSummaryPolicy.buildBlueprintSummary(
                legacy,
                [ task( legacy.id(), 0, TaskStatus.BLOCKED, BlockedReason.AWAITING_USER_INPUT ) ],
                [],
                false,
                T0.plusSeconds( 30 ),
                Duration.ofMinutes( 15 ) )

        when:
        ProjectSummary summary = ProjectSummaryPolicy.buildProjectSummary(
                PROJECT, PROJECT_TEAM, [ engineSummary, editorSummary, legacySummary ] )

        then: "activePriorityTier reflects Editor's P0 even though default Engine blueprint is done"
        summary.defaultBlueprintId() == engine.id()
        summary.blueprintCount() == 3
        summary.blueprints().size() == 3
        summary.activePriorityTier() == "P0"
        summary.totalTasks() == 3
        summary.completedTasks() == 1
        summary.completionPercent() == 33
        summary.awaitingUserInputCount() == 1
        editorSummary.blueprintOverrideApplied()
        editorSummary.needsHumanCount() == 1
    }

    def "buildProjectSummary picks lowest numeric priority rank across multiple active blueprints and avoids archived default"()
    {
        given:
        Blueprint archivedDefault = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Old", "", BlueprintStatus.ARCHIVED, 3, true, T0, T0 )
        Blueprint bpP2 = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Docs", "", BlueprintStatus.ACTIVE, 3, false, T0.plusSeconds( 5 ), T0.plusSeconds( 5 ) )
        Blueprint bpP1 = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Runtime", "", BlueprintStatus.ACTIVE, 3, false, T0.plusSeconds( 10 ), T0.plusSeconds( 10 ) )

        BlueprintSummary sOld = new BlueprintSummary( archivedDefault, "P0", 1, 0, 0, 1, 1, false )
        BlueprintSummary sP2 = new BlueprintSummary( bpP2, "P2", 1, 0, 0, 0, 0, false )
        BlueprintSummary sP1 = new BlueprintSummary( bpP1, "P1", 1, 0, 0, 0, 0, false )

        when:
        ProjectSummary summary = ProjectSummaryPolicy.buildProjectSummary(
                PROJECT, PROJECT_TEAM, [ sOld, sP2, sP1 ] )

        then:
        summary.defaultBlueprintId() == bpP2.id()
        summary.activePriorityTier() == "P1"
        summary.totalTasks() == 2
        summary.awaitingUserInputCount() == 0
    }

    def "selectFallbackDefault chooses oldest non-archived sibling"()
    {
        given:
        Blueprint archivedDefault = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Primary", "", BlueprintStatus.ACTIVE, 3, true, T0, T0 )
        Blueprint archivedOther = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Old", "", BlueprintStatus.ARCHIVED, 3, false, T0.plusSeconds( 5 ), T0.plusSeconds( 5 ) )
        Blueprint newer = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Newer", "", BlueprintStatus.ACTIVE, 3, false, T0.plusSeconds( 30 ), T0.plusSeconds( 30 ) )
        Blueprint oldestActive = new Blueprint(
                BlueprintId.random(), PROJECT_ID, "Oldest Active", "", BlueprintStatus.DRAFT, 3, false, T0.plusSeconds( 15 ), T0.plusSeconds( 15 ) )

        expect:
        ProjectSummaryPolicy.selectFallbackDefault(
                [ archivedDefault, archivedOther, newer, oldestActive ], archivedDefault.id() )
                .map( Blueprint::id ) == Optional.of( oldestActive.id() )
    }

    def "TeamConfigPolicy.buildBlueprintTeamConfig distinguishes project defaults from partial blueprint overrides"()
    {
        given:
        UUID projUuid = PROJECT_ID.value()
        UUID bpUuid = BlueprintId.random().value()
        List<TeamAssignment> projectAssignments = [
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projUuid, AgentRole.ORCHESTRATOR, "claude-opus-4", T0 ),
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projUuid, AgentRole.CODER, "claude-sonnet-4", T0 ),
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projUuid, AgentRole.REVIEWER, "gemini-2.5-pro", T0 )
        ]
        List<TeamAssignment> overrides = [
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.BLUEPRINT, bpUuid, AgentRole.REVIEWER, "gpt-5", T0 )
        ]

        when:
        BlueprintTeamConfig details = TeamConfigPolicy.buildBlueprintTeamConfig( projectAssignments, overrides )

        then:
        details.effectiveTeam().blueprintOverrideApplied()
        details.effectiveTeam().orchestratorModelId() == "claude-opus-4"
        details.effectiveTeam().coderModelIds() == [ "claude-sonnet-4" ]
        details.effectiveTeam().reviewerModelIds() == [ "gpt-5" ]
        details.projectTeam().reviewerModelIds() == [ "gemini-2.5-pro" ]
        details.orchestratorOverride() == null
        details.coderOverrides().isEmpty()
        details.reviewerOverrides() == [ "gpt-5" ]
    }

    private static Task task(
            final BlueprintId blueprintId,
            final int rank,
            final TaskStatus status,
            final BlockedReason reason )
    {
        TaskId id = TaskId.random()
        return new Task(
                id,
                blueprintId,
                "Task " + id,
                "",
                Priority.ofRank( rank ),
                status,
                reason,
                status.isTerminal() ? 100 : 0,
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
