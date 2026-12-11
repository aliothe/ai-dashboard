package com.aidashboard.mcp;

import com.aidashboard.domain.ModelDefinition;
import com.aidashboard.domain.ProjectSummary;
import com.aidashboard.domain.TeamConfig;
import com.aidashboard.service.ModelCatalogService;
import com.aidashboard.service.ProjectService;
import com.aidashboard.service.TeamConfigService;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import io.quarkiverse.mcp.server.ToolCallException;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * MCP tools exposing the local model catalog, top-level projects, and team configurations to AI agents.
 *
 * <p>Thread safety: Stateless and thread-safe when injected services are thread-safe.</p>
 */
@Singleton
public final class ProjectMcpTools
{
    private final ModelCatalogService modelCatalogService;
    private final ProjectService projectService;
    private final TeamConfigService teamConfigService;

    /**
     * Creates a new {@link ProjectMcpTools}.
     *
     * @param modelCatalogService model catalog service; must not be {@code null}
     * @param projectService project service; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     */
    @Inject
    public ProjectMcpTools(
            final ModelCatalogService modelCatalogService,
            final ProjectService projectService,
            final TeamConfigService teamConfigService )
    {
        this.modelCatalogService = Objects.requireNonNull( modelCatalogService, "modelCatalogService must not be null" );
        this.projectService = Objects.requireNonNull( projectService, "projectService must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
    }

    /**
     * Lists enabled AI models available for Orchestrator, Coder, and Reviewer roles.
     *
     * @return enabled {@link ModelDefinition} list
     */
    @Tool( name = "list_models", description = "List enabled AI models from the local catalog." )
    public List<ModelDefinition> listModels()
    {
        return McpToolExecutor.run( () -> modelCatalogService.listModels( false ) );
    }

    /**
     * Lists all projects with their default plan IDs, active priority tiers, team configs, and completion percentages.
     *
     * @return list of {@link ProjectSummary}
     */
    @Tool( name = "list_projects", description = "List all projects with default plan IDs, team configs, active priority tiers, and completion percentages." )
    public List<ProjectSummary> listProjects()
    {
        return McpToolExecutor.run( projectService::listProjectSummaries );
    }

    /**
     * Creates a project, configures its default model team, and provisions its default overview plan atomically.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID from the catalog
     * @param coderModelIds one or more coder model IDs from the catalog
     * @param reviewerModelIds one or more reviewer model IDs from the catalog
     * @param initialPlanTitle optional title for the default overview plan
     * @param initialPlanSummary optional Markdown summary for the default overview plan
     * @param priorityLevels optional number of priority tiers (1..10, default 3)
     * @return created project, default plan, and team configuration
     */
    @Tool( name = "create_project", description = "Create a project with its Orchestrator/Coder/Reviewer model team and default overview plan." )
    public ProjectService.CreatedProject createProject(
            @ToolArg( description = "Project display name." ) final String name,
            @ToolArg( description = "Optional project description." ) final Optional<String> description,
            @ToolArg( description = "Single enabled model ID assigned as Orchestrator." ) final String orchestratorModelId,
            @ToolArg( description = "One or more enabled model IDs assigned as Coders." ) final List<String> coderModelIds,
            @ToolArg( description = "One or more enabled model IDs assigned as Reviewers." ) final List<String> reviewerModelIds,
            @ToolArg( description = "Optional title for the automatically created default overview plan." ) final Optional<String> initialPlanTitle,
            @ToolArg( description = "Optional Markdown overview summary for the default plan." ) final Optional<String> initialPlanSummary,
            @ToolArg( description = "Optional number of priority tiers (1 to 10; defaults to 3: P0, P1, P2)." ) final Optional<Integer> priorityLevels )
    {
        return McpToolExecutor.run( () -> projectService.createProject(
                name,
                description.orElse( "" ),
                orchestratorModelId,
                coderModelIds,
                reviewerModelIds,
                initialPlanTitle.orElse( null ),
                initialPlanSummary.orElse( null ),
                priorityLevels.orElse( null ) ) );
    }

    /**
     * Returns the effective Orchestrator, Coder, and Reviewer team configuration for a plan or project.
     *
     * @param planId optional overview plan ID (resolves plan overrides on top of project defaults)
     * @param projectId optional project ID (resolves project default team when {@code planId} is omitted)
     * @return effective {@link TeamConfig}
     */
    @Tool( name = "get_team_config", description = "Return the effective Orchestrator, Coder, and Reviewer models for a planId or projectId." )
    public TeamConfig getTeamConfig(
            @ToolArg( description = "Overview plan ID (takes precedence over projectId if provided)." ) final Optional<String> planId,
            @ToolArg( description = "Project ID when looking up project-level defaults." ) final Optional<String> projectId )
    {
        return McpToolExecutor.run( () ->
        {
            if( planId.isPresent() && !planId.get().isBlank() )
            {
                return teamConfigService.getEffectivePlanTeam( planId.get().trim() );
            }
            if( projectId.isPresent() && !projectId.get().isBlank() )
            {
                return teamConfigService.getProjectTeam( projectId.get().trim() );
            }
            throw new ToolCallException( "Provide either 'planId' or 'projectId'." );
        } );
    }
}
