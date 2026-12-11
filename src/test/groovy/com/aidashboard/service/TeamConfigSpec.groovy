package com.aidashboard.service

import com.aidashboard.domain.AgentRole
import com.aidashboard.domain.DomainValidationException
import com.aidashboard.domain.OverviewPlan
import com.aidashboard.domain.Priority
import com.aidashboard.domain.TeamConfig
import com.aidashboard.domain.UnauthorizedModelRoleException
import com.aidashboard.support.SqliteTestHarness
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

    def "plan inherits project team defaults and supports partial per-plan overrides and reset"()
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
        OverviewPlan secondPlan = harness.planService.createPlan(
                created.project().id(),
                "Security hardening",
                "Use GPT-5 as reviewer",
                4,
                null,
                null,
                [ "gpt-5" ] )

        when:
        TeamConfig defaultTeam = harness.teamConfigService.getEffectivePlanTeam( created.defaultPlan().id() )
        TeamConfig overriddenTeam = harness.teamConfigService.getEffectivePlanTeam( secondPlan.id() )

        then:
        !defaultTeam.planOverrideApplied()
        defaultTeam.orchestratorModelId() == "claude-opus-4"
        defaultTeam.coderModelIds() == [ "claude-sonnet-4", "qwen2.5-coder-32b" ]
        defaultTeam.reviewerModelIds() == [ "gemini-2.5-pro" ]

        overriddenTeam.planOverrideApplied()
        overriddenTeam.orchestratorModelId() == "claude-opus-4"
        overriddenTeam.coderModelIds() == [ "claude-sonnet-4", "qwen2.5-coder-32b" ]
        overriddenTeam.reviewerModelIds() == [ "gpt-5" ]

        when:
        TeamConfig cleared = harness.teamConfigService.clearPlanTeamOverride( secondPlan.id() )

        then:
        !cleared.planOverrideApplied()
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
                3 )
        harness.taskWorkflowService.createTask(
                created.defaultPlan().id(),
                "orch-1",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Implement auth",
                "",
                Priority.ofRank( 0 ) )

        when:
        harness.taskWorkflowService.claimNextTask(
                created.defaultPlan().id(),
                "rogue-agent",
                AgentRole.CODER,
                "gemini-2.5-pro" )

        then:
        UnauthorizedModelRoleException ex = thrown()
        ex.requiredRole() == AgentRole.CODER
        ex.allowedModelIds() == [ "claude-sonnet-4" ]
    }
}
