package se.acme.aidashboard.mcp;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintSnapshot;
import se.acme.aidashboard.domain.BlueprintSummary;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.service.BlueprintService;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * MCP tools exposing blueprint discovery, creation, and priority-gated snapshots to AI agents.
 *
 * <p>Thread safety: Stateless and thread-safe when injected services are thread-safe.</p>
 */
@Singleton
public final class BlueprintMcpTools
{
    private final McpAccess access;
    private final BlueprintService blueprintService;

    /**
     * Creates a new {@link BlueprintMcpTools}.
     *
     * @param access MCP authorization boundary
     * @param blueprintService blueprint service; must not be {@code null}
     */
    @Inject
    BlueprintMcpTools( final McpAccess access, final BlueprintService blueprintService )
    {
        this.access = Objects.requireNonNull( access, "access must not be null" );
        this.blueprintService = Objects.requireNonNull( blueprintService, "blueprintService must not be null" );
    }

    /**
     * Lists all blueprints belonging to a project with progress, active priority tier, and attention summaries.
     *
     * @param projectId owning project identifier
     * @return list of {@link BlueprintSummary}
     */
    @Tool( name = "list_blueprints", description = "List all blueprints belonging to a project with progress, active priority tier, attention counts, and team override indicators." )
    public List<BlueprintSummary> listBlueprints(
            @ToolArg( description = "Owning project ID (UUID)." ) final String projectId )
    {
        return McpToolExecutor.run( () -> blueprintService.listBlueprintSummaries( ProjectId.parse( projectId ) ) );
    }

    /**
     * Creates an additional blueprint under an existing project with configurable priority levels and optional
     * per-blueprint team overrides.
     *
     * @param projectId owning project ID
     * @param title blueprint title
     * @param summaryMarkdown optional blueprint summary in Markdown
     * @param priorityLevels optional number of priority tiers (1..10, default 3)
     * @param orchestratorOverride optional orchestrator model override
     * @param coderOverrides optional coder model overrides
     * @param reviewerOverrides optional reviewer model overrides
     * @param startImmediately compatibility flag that must be false or absent
     * @return persisted {@link Blueprint}
     */
    @Tool( name = "create_blueprint", description = "Create an additional blueprint under a project with optional priority level count, team overrides, and DRAFT initial state." )
    public Blueprint createBlueprint(
            @ToolArg( description = "Owning project ID." ) final String projectId,
            @ToolArg( description = "Blueprint title." ) final String title,
            @ToolArg( description = "Optional Markdown blueprint summary." ) final Optional<String> summaryMarkdown,
            @ToolArg( description = "Optional priority level count (1 to 10; defaults to 3)." ) final Optional<Integer> priorityLevels,
            @ToolArg( description = "Optional Orchestrator model override for this blueprint." ) final Optional<String> orchestratorOverride,
            @ToolArg( description = "Optional Coder model overrides for this blueprint." ) final Optional<List<String>> coderOverrides,
            @ToolArg( description = "Optional Reviewer model overrides for this blueprint." ) final Optional<List<String>> reviewerOverrides,
            @ToolArg( description = "Omit or set to false. Only the operator can activate a draft." ) final Optional<Boolean> startImmediately )
    {
        return McpToolExecutor.createDraft( startImmediately, () ->
        {
            access.requireProjectWrite();
            return blueprintService.createBlueprint(
                    ProjectId.parse( projectId ),
                    title,
                    summaryMarkdown.orElse( "" ),
                    priorityLevels.orElse( null ),
                    orchestratorOverride.orElse( null ),
                    coderOverrides.orElse( null ),
                    reviewerOverrides.orElse( null ) );
        } );
    }

    /**
     * Updates a blueprint's title, Markdown summary, or priority tier count as the configured Orchestrator model.
     *
     * @param blueprintId blueprint identifier
     * @param agentId orchestrator agent identifier
     * @param modelId authorized orchestrator model ID
     * @param title optional new blueprint title
     * @param summaryMarkdown optional new architectural summary in Markdown
     * @param priorityLevels optional new priority level count (1..10)
     * @return updated {@link Blueprint}
     */
    @Tool( name = "update_blueprint", description = "Update a blueprint's title, Markdown summary, or priority level count as the configured ORCHESTRATOR model (preserves DRAFT/ACTIVE lifecycle approval rules)." )
    public Blueprint updateBlueprint(
            @ToolArg( description = "Blueprint ID (UUID)." ) final String blueprintId,
            @ToolArg( description = "Orchestrator agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized ORCHESTRATOR model ID for this blueprint." ) final String modelId,
            @ToolArg( description = "Optional new blueprint title." ) final Optional<String> title,
            @ToolArg( description = "Optional new Markdown blueprint summary." ) final Optional<String> summaryMarkdown,
            @ToolArg( description = "Optional new priority level count (1 to 10)." ) final Optional<Integer> priorityLevels )
    {
        return McpToolExecutor.run( () ->
        {
            access.requireActor( agentId, AgentRole.ORCHESTRATOR, modelId );
            return blueprintService.updateBlueprintByAgent(
                    BlueprintId.parse( blueprintId ),
                    agentId,
                    modelId,
                    title.orElse( null ),
                    summaryMarkdown.orElse( null ),
                    priorityLevels.orElse( null ) );
        } );
    }

    /**
     * Returns the full blueprint snapshot, effective team config, active priority tier, and grouped priority lanes.
     *
     * @param blueprintId blueprint identifier
     * @return immutable {@link BlueprintSnapshot}
     */
    @Tool( name = "get_blueprint", description = "Get a blueprint with its effective team config, active priority tier, and tasks grouped by priority with lock status." )
    public BlueprintSnapshot getBlueprint(
            @ToolArg( description = "Blueprint ID (UUID)." ) final String blueprintId )
    {
        return McpToolExecutor.run( () -> blueprintService.getBlueprintSnapshot( BlueprintId.parse( blueprintId ) ) );
    }
}
