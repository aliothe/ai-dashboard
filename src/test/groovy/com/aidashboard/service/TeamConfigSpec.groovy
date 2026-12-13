package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.TeamConfig
import se.acme.aidashboard.domain.UnauthorizedModelRoleException
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ModelCatalogService
import se.acme.aidashboard.service.ProjectService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path

class TeamConfigSpec extends Specification
{
    @TempDir
    Path tempDir

    SqliteTestHarness harness

    def setup()
    {
        harness = new SqliteTestHarness( tempDir )
    }

    def "blueprint inherits project team defaults and supports partial per-blueprint overrides and reset"()
    {
        given:
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Alpha",
                "Test project",
                "claude-opus-4",
                [ "claude-sonnet-4", "qwen2.5-coder-32b" ],
                [ "gemini-2.5-pro" ],
                null,
                null,
                null )
        Blueprint secondBlueprint = harness.blueprintService.createBlueprint(
                created.project().id(),
                "Security hardening",
                "Use GPT-5 as reviewer",
                4,
                null,
                null,
                [ "gpt-5" ] )

        when:
        TeamConfig defaultTeam = harness.teamConfigService.getEffectiveBlueprintTeam( created.defaultBlueprint().id() )
        TeamConfig overriddenTeam = harness.teamConfigService.getEffectiveBlueprintTeam( secondBlueprint.id() )

        then:
        !defaultTeam.blueprintOverrideApplied()
        defaultTeam.orchestratorModelId() == "claude-opus-4"
        defaultTeam.coderModelIds() == [ "claude-sonnet-4", "qwen2.5-coder-32b" ]
        defaultTeam.reviewerModelIds() == [ "gemini-2.5-pro" ]

        overriddenTeam.blueprintOverrideApplied()
        overriddenTeam.orchestratorModelId() == "claude-opus-4"
        overriddenTeam.coderModelIds() == [ "claude-sonnet-4", "qwen2.5-coder-32b" ]
        overriddenTeam.reviewerModelIds() == [ "gpt-5" ]

        when:
        TeamConfig cleared = harness.teamConfigService.clearBlueprintTeamOverride( secondBlueprint.id() )

        then:
        !cleared.blueprintOverrideApplied()
        cleared.reviewerModelIds() == [ "gemini-2.5-pro" ]
    }

    def "rejects assigning disabled or unknown models to a team"()
    {
        given:
        harness.modelCatalogService.updateModel( "gemini-2.5-flash", null, null, false )

        when:
        harness.projectService.createProject(
                "Bad team",
                "",
                "claude-opus-4",
                [ "gemini-2.5-flash" ],
                [ "gemini-2.5-pro" ],
                null,
                null,
                3 )

        then:
        thrown( DomainValidationException )

        when:
        harness.projectService.createProject(
                "Unknown model team",
                "",
                "does-not-exist",
                [ "claude-sonnet-4" ],
                [ "gemini-2.5-pro" ],
                null,
                null,
                3 )

        then:
        thrown( DomainValidationException )
    }

    def "enforces role and model authorization when claiming tasks"()
    {
        given:
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Role Auth",
                "",
                "claude-opus-4",
                [ "claude-sonnet-4" ],
                [ "gemini-2.5-pro" ],
                null,
                null,
                3,
                true )
        harness.taskWorkflowService.createTask(
                created.defaultBlueprint().id(),
                "orch-1",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Implement auth",
                "",
                Priority.ofRank( 0 ) )

        when:
        harness.taskWorkflowService.claimNextTask(
                created.defaultBlueprint().id(),
                "rogue-agent",
                AgentRole.CODER,
                "gemini-2.5-pro" )

        then:
        UnauthorizedModelRoleException ex = thrown()
        ex.requiredRole() == AgentRole.CODER
        ex.allowedModelIds() == [ "claude-sonnet-4" ]
    }

    def "syncAvailableModels upserts harness models, optionally disables removed harness models, and emits SSE event"()
    {
        given:
        harness.events.clear()

        when: "harness syncs two models"
        ModelCatalogService.ModelSyncResult first = harness.modelCatalogService.syncAvailableModels(
                "Antigravity",
                [
                        new ModelCatalogService.ModelSyncItem( "agy-gemini-pro", "Gemini Pro (Antigravity)", null ),
                        new ModelCatalogService.ModelSyncItem( "agy-claude-sonnet", "Claude Sonnet (Antigravity)", null )
                ],
                false )

        then:
        first.insertedCount() == 2
        first.updatedCount() == 0
        first.disabledCount() == 0
        first.enabledModels()*.id().containsAll( [ "agy-gemini-pro", "agy-claude-sonnet" ] )
        harness.events.published.any { it.type() == "model.updated" }

        when: "harness re-syncs with one model removed and disableMissingFromHarness=true"
        ModelCatalogService.ModelSyncResult second = harness.modelCatalogService.syncAvailableModels(
                "Antigravity",
                [
                        new ModelCatalogService.ModelSyncItem( "agy-gemini-pro", "Gemini Pro v2", null )
                ],
                true )

        then:
        second.insertedCount() == 0
        second.updatedCount() == 1
        second.disabledCount() == 1
        second.enabledModels()*.id().contains( "agy-gemini-pro" )
        !second.enabledModels()*.id().contains( "agy-claude-sonnet" )
        second.enabledModels()*.id().contains( "qwen2.5-coder-32b" )

        when: "harness syncs with replaceCatalog=true to hide default placeholder models"
        ModelCatalogService.ModelSyncResult replaced = harness.modelCatalogService.syncAvailableModels(
                "Antigravity",
                [
                        new ModelCatalogService.ModelSyncItem( "gemini-4-neon-high", "Gemini 4 Neon (High)", "Antigravity" ),
                        new ModelCatalogService.ModelSyncItem( "claude-sonnet-5-5-medium", "Claude Sonnet 5.5 (Medium)", "Antigravity" )
                ],
                false,
                true )

        then:
        replaced.insertedCount() == 2
        replaced.disabledCount() >= 6
        replaced.enabledModels()*.id().toSet() == [ "gemini-4-neon-high", "claude-sonnet-5-5-medium" ].toSet()
    }
}
