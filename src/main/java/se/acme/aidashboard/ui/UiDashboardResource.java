package se.acme.aidashboard.ui;

import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintSnapshot;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.BlueprintSummary;
import se.acme.aidashboard.domain.BlueprintTeamConfig;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.ModelTelemetry;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ProjectSummary;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.service.BlueprintService;
import se.acme.aidashboard.service.ModelTelemetryService;
import se.acme.aidashboard.service.ProjectService;
import se.acme.aidashboard.service.TaskWorkflowService;
import se.acme.aidashboard.service.TeamConfigService;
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
 * Minimal browser UI endpoints exposing project, blueprint, team configuration, and manual task controls.
 *
 * <p>AI agents interact exclusively through the MCP tools in {@code se.acme.aidashboard.mcp}; this resource exists
 * solely for the local Web Components UI.</p>
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@OperatorEndpoint
@Path( "/ui/api" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiDashboardResource
{
    private static final String HUMAN_ACTOR = "local-user";

    private final ProjectService projectService;
    private final BlueprintService blueprintService;
    private final TeamConfigService teamConfigService;
    private final TaskWorkflowService taskWorkflowService;
    private final ModelTelemetryService telemetryService;

    /**
     * Creates a new {@link UiDashboardResource}.
     *
     * @param projectService project service; must not be {@code null}
     * @param blueprintService blueprint service; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param taskWorkflowService task workflow service; must not be {@code null}
     * @param telemetryService model telemetry service; must not be {@code null}
     */
    @Inject
    public UiDashboardResource(
            final ProjectService projectService,
            final BlueprintService blueprintService,
            final TeamConfigService teamConfigService,
            final TaskWorkflowService taskWorkflowService,
            final ModelTelemetryService telemetryService )
    {
        this.projectService = Objects.requireNonNull( projectService, "projectService must not be null" );
        this.blueprintService = Objects.requireNonNull( blueprintService, "blueprintService must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.taskWorkflowService = Objects.requireNonNull( taskWorkflowService, "taskWorkflowService must not be null" );
        this.telemetryService = Objects.requireNonNull( telemetryService, "telemetryService must not be null" );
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
                request.initialBlueprintTitle(),
                request.initialBlueprintSummary(),
                request.priorityLevels(),
                Boolean.TRUE.equals( request.startImmediately() ) );
    }

    @GET
    @Path( "/projects/{projectId}/team" )
    public TeamConfig getProjectTeam( @PathParam( "projectId" ) final String projectId )
    {
        return teamConfigService.getProjectTeam( ProjectId.parse( projectId ) );
    }

    @PUT
    @Path( "/projects/{projectId}/team" )
    public TeamConfig updateProjectTeam(
            @PathParam( "projectId" ) final String projectId,
            final UiRequests.TeamConfigRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return teamConfigService.setProjectTeam(
                ProjectId.parse( projectId ),
                request.orchestratorModelId(),
                request.coderModelIds(),
                request.reviewerModelIds() );
    }

    @GET
    @Path( "/projects/{projectId}/telemetry" )
    public List<ModelTelemetry> getProjectTelemetry( @PathParam( "projectId" ) final String projectId )
    {
        return telemetryService.getProjectTelemetry( ProjectId.parse( projectId ) );
    }

    @GET
    @Path( "/projects/{projectId}/blueprints" )
    public List<Blueprint> listBlueprints( @PathParam( "projectId" ) final String projectId )
    {
        return blueprintService.listBlueprints( ProjectId.parse( projectId ) );
    }

    @GET
    @Path( "/projects/{projectId}/blueprint-summaries" )
    public List<BlueprintSummary> listBlueprintSummaries( @PathParam( "projectId" ) final String projectId )
    {
        return blueprintService.listBlueprintSummaries( ProjectId.parse( projectId ) );
    }

    @POST
    @Path( "/projects/{projectId}/blueprints" )
    public Blueprint createBlueprint(
            @PathParam( "projectId" ) final String projectId,
            final UiRequests.CreateBlueprintRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return blueprintService.createBlueprint(
                ProjectId.parse( projectId ),
                request.title(),
                request.summaryMarkdown(),
                request.priorityLevels(),
                request.orchestratorOverride(),
                request.coderOverrides(),
                request.reviewerOverrides(),
                Boolean.TRUE.equals( request.startImmediately() ),
                Boolean.TRUE.equals( request.setAsDefault() ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/default" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint setDefaultBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.setDefaultBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/complete" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint completeBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.completeBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/unarchive" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint unarchiveBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.unarchiveBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @GET
    @Path( "/blueprints/{blueprintId}/team" )
    public BlueprintTeamConfig getBlueprintTeam( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return teamConfigService.getBlueprintTeamDetails( BlueprintId.parse( blueprintId ) );
    }

    @GET
    @Path( "/blueprints/{blueprintId}/telemetry" )
    public List<ModelTelemetry> getBlueprintTelemetry( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return telemetryService.getBlueprintTelemetry( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/approve" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint approveBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.approveBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/pause" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint pauseBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.pauseBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/resume" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint resumeBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.resumeBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/archive" )
    @Consumes( MediaType.WILDCARD )
    public Blueprint archiveBlueprint( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.archiveBlueprint( BlueprintId.parse( blueprintId ) );
    }

    @GET
    @Path( "/blueprints/{blueprintId}" )
    public BlueprintSnapshot getBlueprintSnapshot( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return blueprintService.getBlueprintSnapshot( BlueprintId.parse( blueprintId ) );
    }

    @PATCH
    @Path( "/blueprints/{blueprintId}" )
    public Blueprint updateBlueprint(
            @PathParam( "blueprintId" ) final String blueprintId,
            final UiRequests.UpdateBlueprintRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        final BlueprintStatus status = request.status() == null ? null : parseBlueprintStatus( request.status() );
        return blueprintService.updateBlueprint(
                BlueprintId.parse( blueprintId ),
                request.title(),
                request.summaryMarkdown(),
                status,
                request.priorityLevels() );
    }

    @PUT
    @Path( "/blueprints/{blueprintId}/team-override" )
    public TeamConfig setBlueprintTeamOverride(
            @PathParam( "blueprintId" ) final String blueprintId,
            final UiRequests.TeamConfigRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return teamConfigService.setBlueprintTeamOverride(
                BlueprintId.parse( blueprintId ),
                request.orchestratorModelId(),
                request.coderModelIds(),
                request.reviewerModelIds() );
    }

    @DELETE
    @Path( "/blueprints/{blueprintId}/team-override" )
    public TeamConfig clearBlueprintTeamOverride( @PathParam( "blueprintId" ) final String blueprintId )
    {
        return teamConfigService.clearBlueprintTeamOverride( BlueprintId.parse( blueprintId ) );
    }

    @POST
    @Path( "/blueprints/{blueprintId}/tasks" )
    public TaskWorkflowService.CreateTaskResult createTask(
            @PathParam( "blueprintId" ) final String blueprintId,
            final UiRequests.CreateTaskRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return taskWorkflowService.createTask(
                BlueprintId.parse( blueprintId ),
                HUMAN_ACTOR,
                null,
                null,
                request.title(),
                request.description(),
                Priority.parse( request.priority() ) );
    }

    @PATCH
    @Path( "/tasks/{taskId}" )
    public TaskWorkflowService.UpdateTaskResult updateTask(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.UpdateTaskRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        final Priority priority = ( request.priority() == null || request.priority().isBlank() )
                ? null
                : Priority.parse( request.priority() );
        return taskWorkflowService.updateTask(
                TaskId.parse( taskId ), HUMAN_ACTOR, null, null, request.title(), request.description(), priority );
    }

    @POST
    @Path( "/tasks/{taskId}/comments" )
    public Object addTaskComment(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.NoteRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return taskWorkflowService.addHumanComment( TaskId.parse( taskId ), HUMAN_ACTOR, request.note() );
    }

    @POST
    @Path( "/tasks/{taskId}/release" )
    public Object releaseTaskClaim(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.NoteRequest request )
    {
        final String note = request == null ? "" : request.note();
        return taskWorkflowService.releaseClaim( TaskId.parse( taskId ), HUMAN_ACTOR, note );
    }

    @POST
    @Path( "/tasks/{taskId}/human-approve" )
    public TaskWorkflowService.TerminalTransitionResult approveTaskAsHuman(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.NoteRequest request )
    {
        final String note = request == null ? "" : request.note();
        return taskWorkflowService.approveTaskAsHuman( TaskId.parse( taskId ), HUMAN_ACTOR, note );
    }

    @POST
    @Path( "/tasks/{taskId}/human-request-changes" )
    public Object requestChangesAsHuman(
            @PathParam( "taskId" ) final String taskId,
            final UiRequests.NoteRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return taskWorkflowService.requestChangesAsHuman( TaskId.parse( taskId ), HUMAN_ACTOR, request.note() );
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
        final TaskId parsedTaskId = TaskId.parse( taskId );
        final String action = request.action().trim().toUpperCase( Locale.ROOT );
        final String note = request.note() == null ? "" : request.note().trim();
        return switch( action )
        {
            case "BLOCK_MANUAL" -> taskWorkflowService.blockTask(
                    parsedTaskId, HUMAN_ACTOR, null, null, null, BlockedReason.MANUAL,
                    note.isEmpty() ? "Blocked manually from dashboard" : note );
            case "AWAITING_USER_INPUT" -> taskWorkflowService.blockTask(
                    parsedTaskId, HUMAN_ACTOR, null, null, null, BlockedReason.AWAITING_USER_INPUT,
                    note.isEmpty() ? "Waiting on user input" : note );
            case "UNBLOCK_MANUAL" -> taskWorkflowService.unblockTaskManually( parsedTaskId, HUMAN_ACTOR, note );
            case "CANCEL" -> taskWorkflowService.cancelTask(
                    parsedTaskId, HUMAN_ACTOR, null, null, note.isEmpty() ? "Cancelled from dashboard" : note );
            case "REOPEN" -> taskWorkflowService.reopenTask( parsedTaskId, HUMAN_ACTOR, note );
            default -> throw new DomainValidationException(
                    "Unsupported task action: '" + request.action()
                            + "'. Expected BLOCK_MANUAL, AWAITING_USER_INPUT, UNBLOCK_MANUAL, CANCEL, or REOPEN." );
        };
    }

    @GET
    @Path( "/tasks/{taskId}/events" )
    public List<TaskEvent> getTaskEvents( @PathParam( "taskId" ) final String taskId )
    {
        return taskWorkflowService.getTaskEvents( TaskId.parse( taskId ) );
    }

    @GET
    @Path( "/activity" )
    public List<TaskEvent> getRecentActivity(
            @QueryParam( "limit" ) @DefaultValue( "40" ) final int limit,
            @QueryParam( "projectId" ) final String projectId,
            @QueryParam( "blueprintId" ) final String blueprintId )
    {
        if( blueprintId != null && !blueprintId.isBlank() )
        {
            return taskWorkflowService.getRecentEventsByBlueprint( BlueprintId.parse( blueprintId ), limit );
        }
        if( projectId != null && !projectId.isBlank() )
        {
            return taskWorkflowService.getRecentEventsByProject( ProjectId.parse( projectId ), limit );
        }
        return taskWorkflowService.getRecentEvents( limit );
    }

    private static BlueprintStatus parseBlueprintStatus( final String raw )
    {
        try
        {
            return BlueprintStatus.valueOf( raw.trim().toUpperCase( Locale.ROOT ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException(
                    "Invalid blueprint status '" + raw + "'. Expected DRAFT, ACTIVE, PAUSED, COMPLETED, or ARCHIVED." );
        }
    }
}
