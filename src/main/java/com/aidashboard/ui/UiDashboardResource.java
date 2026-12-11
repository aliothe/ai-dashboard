package com.aidashboard.ui;

import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanSnapshot;
import com.aidashboard.domain.PlanStatus;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.ProjectSummary;
import com.aidashboard.domain.TaskEvent;
import com.aidashboard.domain.TeamConfig;
import com.aidashboard.service.PlanService;
import com.aidashboard.service.ProjectService;
import com.aidashboard.service.TaskWorkflowService;
import com.aidashboard.service.TeamConfigService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Minimal browser UI endpoints exposing project, plan, team configuration, and manual task controls.
 *
 * <p>AI agents interact exclusively through the MCP tools in {@code com.aidashboard.mcp}; this resource exists solely
 * for the local Web Components UI.</p>
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@Path( "/ui/api" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiDashboardResource
{
    private static final String HUMAN_ACTOR = "local-user";

    private final ProjectService projectService;
    private final PlanService planService;
    private final TeamConfigService teamConfigService;
    private final TaskWorkflowService taskWorkflowService;

    /**
     * Creates a new {@link UiDashboardResource}.
     *
     * @param projectService project service; must not be {@code null}
     * @param planService plan service; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param taskWorkflowService task workflow service; must not be {@code null}
     */
    @Inject
    public UiDashboardResource(
            final ProjectService projectService,
            final PlanService planService,
            final TeamConfigService teamConfigService,
            final TaskWorkflowService taskWorkflowService )
    {
        this.projectService = Objects.requireNonNull( projectService, "projectService must not be null" );
        this.planService = Objects.requireNonNull( planService, "planService must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.taskWorkflowService = Objects.requireNonNull( taskWorkflowService, "taskWorkflowService must not be null" );
    }

    @GET
    @Path( "/projects" )
    public List<ProjectSummary> listProjects()
    {
        return projectService.listProjectSummaries();
    }

    @POST
    @Path( "/projects" )
    public ProjectService.CreatedProject createProject( final UiRequests.CreateProjectRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return projectService.createProject(
                request.name(),
                request.description(),
                request.orchestratorModelId(),
                request.coderModelIds(),
                request.reviewerModelIds(),
                request.initialPlanTitle(),
                request.initialPlanSummary(),
                request.priorityLevels() );
    }

    @GET
    @Path( "/projects/{projectId}/team" )
    public TeamConfig getProjectTeam( @PathParam( "projectId" ) final String projectId )
    {
        return teamConfigService.getProjectTeam( projectId );
    }

    @PUT
    @Path( "/projects/{projectId}/team" )
    public TeamConfig updateProjectTeam(
            @PathParam( "projectId" ) final String projectId,
            final UiRequests.TeamConfigRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return teamConfigService.setProjectTeam(
                projectId,
                request.orchestratorModelId(),
                request.coderModelIds(),
                request.reviewerModelIds() );
    }

    @GET
    @Path( "/projects/{projectId}/plans" )
    public List<OverviewPlan> listPlans( @PathParam( "projectId" ) final String projectId )
    {
        return planService.listPlans( projectId );
    }

    @POST
    @Path( "/projects/{projectId}/plans" )
    public OverviewPlan createPlan(
            @PathParam( "projectId" ) final String projectId,
            final UiRequests.CreatePlanRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return planService.createPlan(
                projectId,
                request.title(),
                request.summaryMarkdown(),
                request.priorityLevels(),
                request.orchestratorOverride(),
                request.coderOverrides(),
                request.reviewerOverrides() );
    }

    @GET
    @Path( "/plans/{planId}" )
    public PlanSnapshot getPlanSnapshot( @PathParam( "planId" ) final String planId )
    {
        return planService.getPlanSnapshot( planId );
    }

    @PATCH
    @Path( "/plans/{planId}" )
    public OverviewPlan updatePlan(
            @PathParam( "planId" ) final String planId,
            final UiRequests.UpdatePlanRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        final PlanStatus status = request.status() == null ? null : parsePlanStatus( request.status() );
        return planService.updatePlan(
                planId,
                request.title(),
                request.summaryMarkdown(),
                status,
                request.priorityLevels() );
    }

    @PUT
    @Path( "/plans/{planId}/team-override" )
    public TeamConfig setPlanTeamOverride(
            @PathParam( "planId" ) final String planId,
            final UiRequests.TeamConfigRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return teamConfigService.setPlanTeamOverride(
                planId,
                request.orchestratorModelId(),
                request.coderModelIds(),
                request.reviewerModelIds() );
    }

    @DELETE
    @Path( "/plans/{planId}/team-override" )
    public TeamConfig clearPlanTeamOverride( @PathParam( "planId" ) final String planId )
    {
        return teamConfigService.clearPlanTeamOverride( planId );
    }

    @POST
    @Path( "/plans/{planId}/tasks" )
    public TaskWorkflowService.CreateTaskResult createTask(
            @PathParam( "planId" ) final String planId,
            final UiRequests.CreateTaskRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return taskWorkflowService.createTask(
                planId,
                HUMAN_ACTOR,
                null,
                null,
                request.title(),
                request.description(),
                Priority.parse( request.priority() ) );
    }

    @PATCH
    @Path( "/tasks/{taskId}/action" )
    public Object performTaskAction(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.TaskActionRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        if( request.action() == null || request.action().isBlank() )
        {
            throw new DomainValidationException( "action must not be blank" );
        }
        final String action = request.action().trim().toUpperCase( Locale.ROOT );
        final String note = request.note() == null ? "" : request.note().trim();
        return switch( action )
        {
            case "BLOCK_MANUAL" -> taskWorkflowService.blockTask(
                    taskId, HUMAN_ACTOR, null, null, note.isEmpty() ? "Blocked manually from dashboard" : note );
            case "UNBLOCK_MANUAL" -> taskWorkflowService.unblockTaskManually( taskId, HUMAN_ACTOR, note );
            case "CANCEL" -> taskWorkflowService.cancelTask(
                    taskId, HUMAN_ACTOR, null, null, note.isEmpty() ? "Cancelled from dashboard" : note );
            case "REOPEN" -> taskWorkflowService.reopenTask( taskId, HUMAN_ACTOR, note );
            default -> throw new DomainValidationException(
                    "Unsupported task action: '" + request.action()
                            + "'. Expected BLOCK_MANUAL, UNBLOCK_MANUAL, CANCEL, or REOPEN." );
        };
    }

    @GET
    @Path( "/tasks/{taskId}/events" )
    public List<TaskEvent> getTaskEvents( @PathParam( "taskId" ) final String taskId )
    {
        return taskWorkflowService.getTaskEvents( taskId );
    }

    @GET
    @Path( "/activity" )
    public List<TaskEvent> getRecentActivity(
            @QueryParam( "limit" ) @DefaultValue( "40" ) final int limit )
    {
        return taskWorkflowService.getRecentEvents( limit );
    }

    private static PlanStatus parsePlanStatus( final String raw )
    {
        try
        {
            return PlanStatus.valueOf( raw.trim().toUpperCase( Locale.ROOT ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException(
                    "Invalid plan status '" + raw + "'. Expected ACTIVE, COMPLETED, or ARCHIVED." );
        }
    }
}
