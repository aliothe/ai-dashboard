package com.aidashboard.mcp;

import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanSnapshot;
import com.aidashboard.service.PlanService;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * MCP tools exposing overview plan discovery, creation, and priority-gated snapshots to AI agents.
 *
 * <p>Thread safety: Stateless and thread-safe when injected services are thread-safe.</p>
 */
@Singleton
public final class PlanMcpTools
{
    private final PlanService planService;

    /**
     * Creates a new {@link PlanMcpTools}.
     *
     * @param planService plan service; must not be {@code null}
     */
    @Inject
    public PlanMcpTools( final PlanService planService )
    {
        this.planService = Objects.requireNonNull( planService, "planService must not be null" );
    }

    /**
     * Lists all overview plans belonging to a project.
     *
     * @param projectId owning project identifier
     * @return list of {@link OverviewPlan}
     */
    @Tool( name = "list_plans", description = "List all overview plans belonging to a project." )
    public List<OverviewPlan> listPlans(
            @ToolArg( description = "Owning project ID." ) final String projectId )
    {
        return McpToolExecutor.run( () -> planService.listPlans( projectId ) );
    }

    /**
     * Creates an additional overview plan under an existing project with configurable priority levels and optional
     * per-plan team overrides.
     *
     * @param projectId owning project ID
     * @param title plan title
     * @param summaryMarkdown optional plan summary in Markdown
     * @param priorityLevels optional number of priority tiers (1..10, default 3)
     * @param orchestratorOverride optional orchestrator model override
     * @param coderOverrides optional coder model overrides
     * @param reviewerOverrides optional reviewer model overrides
     * @return persisted {@link OverviewPlan}
     */
    @Tool( name = "create_plan", description = "Create an additional overview plan under a project with optional priority level count and team overrides." )
    public OverviewPlan createPlan(
            @ToolArg( description = "Owning project ID." ) final String projectId,
            @ToolArg( description = "Overview plan title." ) final String title,
            @ToolArg( description = "Optional Markdown overview plan summary." ) final Optional<String> summaryMarkdown,
            @ToolArg( description = "Optional priority level count (1 to 10; defaults to 3)." ) final Optional<Integer> priorityLevels,
            @ToolArg( description = "Optional Orchestrator model override for this plan." ) final Optional<String> orchestratorOverride,
            @ToolArg( description = "Optional Coder model overrides for this plan." ) final Optional<List<String>> coderOverrides,
            @ToolArg( description = "Optional Reviewer model overrides for this plan." ) final Optional<List<String>> reviewerOverrides )
    {
        return McpToolExecutor.run( () -> planService.createPlan(
                projectId,
                title,
                summaryMarkdown.orElse( "" ),
                priorityLevels.orElse( null ),
                orchestratorOverride.orElse( null ),
                coderOverrides.orElse( null ),
                reviewerOverrides.orElse( null ) ) );
    }

    /**
     * Returns the full overview plan snapshot, effective team config, active priority tier, and grouped priority lanes.
     *
     * @param planId overview plan identifier
     * @return immutable {@link PlanSnapshot}
     */
    @Tool( name = "get_plan", description = "Get an overview plan with its effective team config, active priority tier, and tasks grouped by priority with lock status." )
    public PlanSnapshot getPlan(
            @ToolArg( description = "Overview plan ID." ) final String planId )
    {
        return McpToolExecutor.run( () -> planService.getPlanSnapshot( planId ) );
    }
}
