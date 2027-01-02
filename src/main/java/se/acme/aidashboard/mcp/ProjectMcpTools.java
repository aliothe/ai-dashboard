package se.acme.aidashboard.mcp;

import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.ModelTelemetry;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ProjectSummary;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.service.BlueprintService;
import se.acme.aidashboard.service.ModelCatalogService;
import se.acme.aidashboard.service.ModelTelemetryService;
import se.acme.aidashboard.service.ProjectService;
import se.acme.aidashboard.service.TeamConfigService;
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
    private final McpAccess access;
    private final ModelCatalogService modelCatalogService;
    private final ProjectService projectService;
    private final BlueprintService blueprintService;
    private final TeamConfigService teamConfigService;
    private final ModelTelemetryService telemetryService;

    /**
     * Creates a new {@link ProjectMcpTools}.
     *
     * @param access MCP authorization boundary
     * @param modelCatalogService model catalog service; must not be {@code null}
     * @param projectService project service; must not be {@code null}
     * @param blueprintService blueprint service; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param telemetryService model telemetry service; must not be {@code null}
     */
    @Inject
    ProjectMcpTools(
            final McpAccess access,
            final ModelCatalogService modelCatalogService,
            final ProjectService projectService,
            final BlueprintService blueprintService,
            final TeamConfigService teamConfigService,
            final ModelTelemetryService telemetryService )
    {
        this.access = Objects.requireNonNull( access, "access must not be null" );
        this.modelCatalogService = Objects.requireNonNull( modelCatalogService, "modelCatalogService must not be null" );
        this.projectService = Objects.requireNonNull( projectService, "projectService must not be null" );
        this.blueprintService = Objects.requireNonNull( blueprintService, "blueprintService must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.telemetryService = Objects.requireNonNull( telemetryService, "telemetryService must not be null" );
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
     * Upserts the available models reported by an external agent harness (for example, Antigravity) into the local
     * model catalog so you can immediately pick them as Orchestrator, Coders, and Reviewers in the dashboard UI.
     *
     * @param harnessName name of the connecting harness (for example, {@code "Antigravity"})
     * @param sourceId optional stable synchronization source within the harness
     * @param models list of models available in that source
     * @param disableMissingFromHarness optional flag to disable missing models from the syncing source
     * @param replaceCatalog legacy alias for disabling missing models from the syncing source
     * @return {@link ModelCatalogService.ModelSyncResult}
     */
    @Tool( name = "sync_available_models", description = "Publish successfully discovered models from one harness and source. Existing team assignments use the returned dashboard model IDs. Missing models are disabled only within this source and only when requested." )
    public ModelCatalogService.ModelSyncResult syncAvailableModels(
            @ToolArg( description = "Name of the harness (for example 'Antigravity' or 'Codex')." ) final String harnessName,
            @ToolArg( description = "Optional stable source ID within the harness. Defaults to the normalized harness name." ) final Optional<String> sourceId,
            @ToolArg( description = "Non-empty list of available models ({id, displayName, provider}). Use each model's native ID." ) final List<ModelCatalogService.ModelSyncItem> models,
            @ToolArg( description = "Set true only after successful full discovery to disable missing models from this same source." ) final Optional<Boolean> disableMissingFromHarness,
            @ToolArg( description = "Legacy alias for disableMissingFromHarness. Never disables models from another source." ) final Optional<Boolean> replaceCatalog )
    {
        return McpToolExecutor.run( () ->
        {
            access.requireProjectWrite();
            return modelCatalogService.syncAvailableModels(
                    harnessName,
                    sourceId.orElse( null ),
                    models,
                    disableMissingFromHarness.orElse( false ) || replaceCatalog.orElse( false ) );
        } );
    }

    /**
     * Lists all projects with their default blueprint IDs, per-blueprint summaries, active priority tiers, team
     * configs, and completion percentages.
     *
     * @return list of {@link ProjectSummary}
     */
    @Tool( name = "list_projects", description = "List all projects with per-blueprint summaries, default blueprint IDs, team configs, highest active priority tiers, and completion percentages." )
    public List<ProjectSummary> listProjects()
    {
        return McpToolExecutor.run( projectService::listProjectSummaries );
    }

    /**
     * Creates a project, configures its default model team, and provisions its default blueprint atomically.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID from the catalog
     * @param coderModelIds one or more coder model IDs from the catalog
     * @param reviewerModelIds one or more reviewer model IDs from the catalog
     * @param initialBlueprintTitle optional title for the default blueprint
     * @param initialBlueprintSummary optional Markdown summary for the default blueprint
     * @param priorityLevels optional number of priority tiers (1..10, default 3)
     * @param startImmediately compatibility flag that must be false or absent
     * @return created project, default blueprint, and team configuration
     */
    @Tool( name = "create_project", description = "Create a project with its Orchestrator/Coder/Reviewer model team and default blueprint (starts in DRAFT)." )
    public ProjectService.CreatedProject createProject(
            @ToolArg( description = "Project display name." ) final String name,
            @ToolArg( description = "Optional project description." ) final Optional<String> description,
            @ToolArg( description = "Single enabled model ID assigned as Orchestrator." ) final String orchestratorModelId,
            @ToolArg( description = "One or more enabled model IDs assigned as Coders." ) final List<String> coderModelIds,
            @ToolArg( description = "One or more enabled model IDs assigned as Reviewers." ) final List<String> reviewerModelIds,
            @ToolArg( description = "Optional title for the automatically created default blueprint." ) final Optional<String> initialBlueprintTitle,
            @ToolArg( description = "Optional Markdown overview summary for the default blueprint." ) final Optional<String> initialBlueprintSummary,
            @ToolArg( description = "Optional number of priority tiers (1 to 10; defaults to 3: P0, P1, P2)." ) final Optional<Integer> priorityLevels,
            @ToolArg( description = "Omit or set to false. Only the operator can activate a draft." ) final Optional<Boolean> startImmediately )
    {
        return McpToolExecutor.createDraft( startImmediately, () ->
        {
            access.requireProjectWrite();
            return projectService.createProject(
                    name,
                    description.orElse( "" ),
                    orchestratorModelId,
                    coderModelIds,
                    reviewerModelIds,
                    initialBlueprintTitle.orElse( null ),
                    initialBlueprintSummary.orElse( null ),
                    priorityLevels.orElse( null ) );
        } );
    }

    /**
     * Returns the effective Orchestrator, Coder, and Reviewer team configuration for a blueprint or project.
     *
     * @param blueprintId optional blueprint ID (resolves blueprint overrides on top of project defaults)
     * @param projectId optional project ID (resolves project default team when {@code blueprintId} is omitted)
     * @return effective {@link TeamConfig}
     */
    @Tool( name = "get_team_config", description = "Return the effective Orchestrator, Coder, and Reviewer models for a blueprintId or projectId." )
    public TeamConfig getTeamConfig(
            @ToolArg( description = "Blueprint ID (takes precedence over projectId if provided)." ) final Optional<String> blueprintId,
            @ToolArg( description = "Project ID when looking up project-level defaults." ) final Optional<String> projectId )
    {
        return McpToolExecutor.run( () ->
        {
            if( blueprintId.isPresent() && !blueprintId.get().isBlank() )
            {
                return teamConfigService.getEffectiveBlueprintTeam( BlueprintId.parse( blueprintId.get() ) );
            }
            if( projectId.isPresent() && !projectId.get().isBlank() )
            {
                return teamConfigService.getProjectTeam( ProjectId.parse( projectId.get() ) );
            }
            throw new ToolCallException( "Provide either 'blueprintId' or 'projectId'." );
        } );
    }

    /**
     * Structured MCP response containing per-model Coder and Reviewer telemetry for a project or single blueprint.
     *
     * @param projectId owning project identifier
     * @param blueprintId scoped blueprint identifier when filtered to a single blueprint, or {@code null} for whole-project scope
     * @param models per-model telemetry entries
     */
    public record ProjectTelemetryResponse(
            ProjectId projectId,
            BlueprintId blueprintId,
            List<ModelTelemetry> models )
    {
    }

    /**
     * Returns lightweight per-model Coder and Reviewer telemetry for a project or a single blueprint.
     *
     * @param projectId optional project identifier (used when {@code blueprintId} is omitted)
     * @param blueprintId optional blueprint identifier (takes precedence over {@code projectId})
     * @return {@link ProjectTelemetryResponse}
     */
    @Tool( name = "get_model_telemetry", description = "Return per-model Coder and Reviewer performance telemetry (coded tasks, first-pass approval rate, change requests, manual blocks) for a blueprintId or projectId." )
    public ProjectTelemetryResponse getModelTelemetry(
            @ToolArg( description = "Optional project ID (UUID) for whole-project telemetry." ) final Optional<String> projectId,
            @ToolArg( description = "Optional blueprint ID (UUID) for single-blueprint telemetry (takes precedence over projectId)." ) final Optional<String> blueprintId )
    {
        return McpToolExecutor.run( () ->
        {
            if( blueprintId.isPresent() && !blueprintId.get().isBlank() )
            {
                final BlueprintId parsedBlueprintId = BlueprintId.parse( blueprintId.get() );
                final Blueprint blueprint = blueprintService.getBlueprint( parsedBlueprintId );
                return new ProjectTelemetryResponse(
                        blueprint.projectId(),
                        parsedBlueprintId,
                        telemetryService.getBlueprintTelemetry( parsedBlueprintId ) );
            }
            if( projectId.isPresent() && !projectId.get().isBlank() )
            {
                final ProjectId parsedProjectId = ProjectId.parse( projectId.get() );
                return new ProjectTelemetryResponse(
                        parsedProjectId,
                        null,
                        telemetryService.getProjectTelemetry( parsedProjectId ) );
            }
            throw new ToolCallException( "Provide either 'blueprintId' or 'projectId'." );
        } );
    }
}
