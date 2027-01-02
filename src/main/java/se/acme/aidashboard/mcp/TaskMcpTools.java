package se.acme.aidashboard.mcp;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskEvidence;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.service.TaskWorkflowService;
import io.quarkiverse.mcp.server.Tool;
import io.quarkiverse.mcp.server.ToolArg;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * MCP tools for creating prioritized tasks, claiming role-matched work, reporting progress, submitting reviews,
 * and approving or requesting changes under strict priority gating.
 *
 * <p>Thread safety: Stateless and thread-safe when injected services are thread-safe.</p>
 */
@Singleton
public final class TaskMcpTools
{
    private final TaskWorkflowService workflowService;
    private final McpAccess access;

    /**
     * Response returned by {@code claim_next_task} when either a task is claimed or no task is claimable in the active
     * priority tier.
     *
     * @param claimed {@code true} when a task was claimed
     * @param message explanatory message when {@code claimed == false}, or claim confirmation
     * @param task the claimed task, or {@code null} when none is currently eligible
     * @param claimId identifier for the active claim, or {@code null} when no task is claimed
     */
    public record ClaimTaskResponse( boolean claimed, String message, Task task, UUID claimId )
    {
    }

    /**
     * Returns the started task and its active claim identifier.
     *
     * @param task started task
     * @param claimId identifier required to mutate the active claim
     */
    public record StartTaskResponse( @JsonUnwrapped Task task, UUID claimId )
    {
    }

    /**
     * Creates a new {@link TaskMcpTools}.
     *
     * @param workflowService task workflow service; must not be {@code null}
     * @param access MCP authorization boundary
     */
    @Inject
    TaskMcpTools( final TaskWorkflowService workflowService, final McpAccess access )
    {
        this.access = Objects.requireNonNull( access, "access must not be null" );
        this.workflowService = Objects.requireNonNull( workflowService, "workflowService must not be null" );
    }

    /**
     * Adds a task to a blueprint as an authorized Orchestrator model, preempting lower-priority running tasks.
     *
     * @param blueprintId blueprint ID
     * @param agentId orchestrator agent identifier
     * @param modelId orchestrator model identifier
     * @param title task title
     * @param description optional task description
     * @param priority priority label ({@code P0..P(N-1)}) or zero-based rank
     * @return created task and any preempted lower-priority tasks
     */
    @Tool( name = "create_task", description = "Create a prioritized task in a blueprint as the configured Orchestrator model. Automatically moves lower-priority IN_PROGRESS tasks to BLOCKED." )
    public TaskWorkflowService.CreateTaskResult createTask(
            @ToolArg( description = "Blueprint ID." ) final String blueprintId,
            @ToolArg( description = "Agent instance ID." ) final String agentId,
            @ToolArg( description = "Orchestrator model ID configured for this blueprint." ) final String modelId,
            @ToolArg( description = "Concise task title." ) final String title,
            @ToolArg( description = "Optional detailed task description." ) final Optional<String> description,
            @ToolArg( description = "Priority label (for example P0, P1, P2) or zero-based rank." ) final String priority )
    {
        return McpToolExecutor.run( () ->
        {
            access.requireActor( agentId, AgentRole.ORCHESTRATOR, modelId );
            return workflowService.createTask(
                    BlueprintId.parse( blueprintId ),
                    agentId,
                    AgentRole.ORCHESTRATOR,
                    modelId,
                    title,
                    description.orElse( "" ),
                    Priority.parse( priority ) );
        } );
    }

    /**
     * Updates a task's title, description, or priority tier as the configured Orchestrator model.
     *
     * @param taskId task ID
     * @param agentId orchestrator agent identifier
     * @param modelId authorized orchestrator model ID
     * @param title optional new title
     * @param description optional new description
     * @param priority optional new priority label ({@code P0..P(N-1)}) or rank
     * @return update result including any preemption or tier-unlock side effects
     */
    @Tool( name = "update_task", description = "Update a task's title, description, or priority tier as the configured ORCHESTRATOR model." )
    public TaskWorkflowService.UpdateTaskResult updateTask(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Orchestrator agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized ORCHESTRATOR model ID." ) final String modelId,
            @ToolArg( description = "Optional new task title." ) final Optional<String> title,
            @ToolArg( description = "Optional new task description." ) final Optional<String> description,
            @ToolArg( description = "Optional new priority (P0..P(N-1) or rank)." ) final Optional<String> priority )
    {
        return McpToolExecutor.run( () ->
        {
            access.requireActor( agentId, AgentRole.ORCHESTRATOR, modelId );
            return workflowService.updateTask(
                    TaskId.parse( taskId ),
                    agentId,
                    AgentRole.ORCHESTRATOR,
                    modelId,
                    title.orElse( null ),
                    description.orElse( null ),
                    priority.map( Priority::parse ).orElse( null ) );
        } );
    }

    /**
     * Atomically claims the next eligible task in the active priority tier for a configured Coder or Reviewer model.
     *
     * @param blueprintId blueprint ID
     * @param agentId agent instance identifier
     * @param role {@code CODER} or {@code REVIEWER}
     * @param modelId model identifier authorized for {@code role}
     * @return {@link ClaimTaskResponse} indicating whether a task was claimed
     */
    @Tool( name = "claim_next_task", description = "Atomically claim the next eligible TODO task (role=CODER) or unassigned IN_REVIEW task (role=REVIEWER) in the highest active priority tier. Use a reviewer ID distinct from the coder. Returns the active claim ID when assigned." )
    public ClaimTaskResponse claimNextTask(
            @ToolArg( description = "Blueprint ID." ) final String blueprintId,
            @ToolArg( description = "Agent instance ID." ) final String agentId,
            @ToolArg( description = "Agent role: CODER or REVIEWER." ) final String role,
            @ToolArg( description = "Model ID authorized for the given role on this blueprint." ) final String modelId )
    {
        return McpToolExecutor.run( () ->
        {
            final AgentRole parsedRole = parseRole( role );
            final BlueprintId scope = BlueprintId.parse( blueprintId );
            final String reporterId = access.requireWorker( scope, agentId, parsedRole, modelId );
            final Optional<Task> claimed = workflowService.claimNextTask( scope, agentId, parsedRole, modelId, reporterId );
            return claimed
                    .map( task -> new ClaimTaskResponse(
                            true,
                            "Claimed " + task.priority().label() + " task '" + task.title() + "' as " + parsedRole,
                            task,
                            task.claimId() ) )
                    .orElseGet( () -> new ClaimTaskResponse(
                            false,
                            "No claimable task is currently available for role " + parsedRole
                                    + " in the highest active priority tier.",
                            null,
                            null ) );
        } );
    }

    /**
     * Starts a specific {@code TODO} task as an authorized Coder model if the priority gate permits.
     *
     * @param taskId task ID
     * @param agentId coder agent identifier
     * @param modelId authorized coder model ID
     * @return started task and its active claim identifier
     */
    @Tool( name = "start_task", description = "Start a specific TODO task as a configured CODER model if no higher-priority tasks remain incomplete. Returns the active claim ID." )
    public StartTaskResponse startTask(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Coder agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized CODER model ID." ) final String modelId )
    {
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final String reporterId = requireTaskActor( id, agentId, AgentRole.CODER, modelId );
            final Task task = workflowService.startTask( id, agentId, modelId, reporterId );
            return new StartTaskResponse( task, task.claimId() );
        } );
    }

    /**
     * Reports incremental progress (0..100) and a note on an {@code IN_PROGRESS} task as an authorized Coder model.
     *
     * @param taskId task ID
     * @param agentId coder agent identifier
     * @param modelId authorized coder model ID
     * @param claimId active worker claim identifier
     * @param progressPercent completion percentage (0..100)
     * @param note progress note
     * @return updated {@link Task}
     */
    @Tool( name = "report_task_progress", description = "Report incremental coding progress (0..100) and a status note for an IN_PROGRESS task." )
    public Task reportTaskProgress(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Coder agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized CODER model ID." ) final String modelId,
            @ToolArg( description = "Active claim ID from claim_next_task or start_task." ) final String claimId,
            @ToolArg( description = "Completion percentage from 0 to 100." ) final int progressPercent,
            @ToolArg( description = "Progress update note." ) final String note )
    {
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final String reporterId = requireTaskActor( id, agentId, AgentRole.CODER, modelId );
            return workflowService.reportProgress(
                    id, agentId, modelId, parseClaimId( claimId ), progressPercent, note, reporterId );
        } );
    }

    /**
     * Submits an {@code IN_PROGRESS} task for review by a configured Reviewer model.
     *
     * @param taskId task ID
     * @param agentId coder agent identifier
     * @param modelId authorized coder model ID
     * @param claimId active worker claim identifier
     * @param summaryNote optional implementation summary for the reviewer
     * @return updated {@link Task} in {@code IN_REVIEW}
     */
    @Tool( name = "submit_for_review", description = "Submit your claimed IN_PROGRESS task for review (transitions to IN_REVIEW) with optional structured work evidence (branch/commit, changed files, test summary). Lower priority tiers stay locked until a Reviewer approves." )
    public Task submitForReview(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Coder agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized CODER model ID." ) final String modelId,
            @ToolArg( description = "Active claim ID from claim_next_task or start_task." ) final String claimId,
            @ToolArg( description = "Optional summary of completed changes for the reviewer." ) final Optional<String> summaryNote,
            @ToolArg( description = "Optional git branch or commit SHA for reviewer verification." ) final Optional<String> branchOrCommit,
            @ToolArg( description = "Optional list of modified file paths." ) final Optional<List<String>> changedFiles,
            @ToolArg( description = "Optional test command executed (for example './gradlew test')." ) final Optional<String> testCommand,
            @ToolArg( description = "Optional test result summary (for example '28 passed, 0 failed')." ) final Optional<String> testSummary,
            @ToolArg( description = "Optional concise summary of behavioral diff." ) final Optional<String> diffSummary )
    {
        final TaskEvidence evidence = new TaskEvidence(
                branchOrCommit.orElse( "" ),
                changedFiles.orElse( List.of() ),
                testCommand.orElse( "" ),
                testSummary.orElse( "" ),
                diffSummary.orElse( "" ) );
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final String reporterId = requireTaskActor( id, agentId, AgentRole.CODER, modelId );
            return workflowService.submitForReview(
                    id, agentId, modelId, parseClaimId( claimId ), summaryNote.orElse( "" ), evidence, reporterId );
        } );
    }

    /**
     * Approves an {@code IN_REVIEW} task as an authorized Reviewer model, marking it {@code DONE} and unlocking the
     * next priority tier (and returning preempted tasks to {@code TODO}) if complete.
     *
     * @param taskId task ID
     * @param agentId reviewer agent identifier
     * @param modelId authorized reviewer model ID
     * @param claimId active worker claim identifier
     * @param reviewNote optional approval note
     * @return completion result including unlocked tier and auto-unblocked tasks
     */
    @Tool( name = "approve_task", description = "Approve an IN_REVIEW task as its assigned reviewer using the claimed agent and model IDs, marking it DONE and unlocking the next priority tier if complete." )
    public TaskWorkflowService.TerminalTransitionResult approveTask(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Reviewer agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized REVIEWER model ID." ) final String modelId,
            @ToolArg( description = "Active claim ID from claim_next_task or start_task." ) final String claimId,
            @ToolArg( description = "Optional review approval note." ) final Optional<String> reviewNote )
    {
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final String reporterId = requireTaskActor( id, agentId, AgentRole.REVIEWER, modelId );
            return workflowService.approveTask(
                    id, agentId, modelId, parseClaimId( claimId ), reviewNote.orElse( "" ), reporterId );
        } );
    }

    /**
     * Rejects an {@code IN_REVIEW} task as an authorized Reviewer model, returning it to {@code TODO} with feedback.
     *
     * @param taskId task ID
     * @param agentId reviewer agent identifier
     * @param modelId authorized reviewer model ID
     * @param claimId active worker claim identifier
     * @param feedbackNote required review feedback explaining what to fix
     * @return updated {@link Task} returned to {@code TODO}
     */
    @Tool( name = "request_changes", description = "Request changes on an IN_REVIEW task as its assigned reviewer using the claimed agent and model IDs, returning it to TODO while keeping lower priority tiers locked." )
    public Task requestChanges(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Reviewer agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized REVIEWER model ID." ) final String modelId,
            @ToolArg( description = "Active claim ID from claim_next_task or start_task." ) final String claimId,
            @ToolArg( description = "Required feedback describing requested changes." ) final String feedbackNote )
    {
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final String reporterId = requireTaskActor( id, agentId, AgentRole.REVIEWER, modelId );
            return workflowService.requestChanges(
                    id, agentId, modelId, parseClaimId( claimId ), feedbackNote, reporterId );
        } );
    }

    /**
     * Marks an {@code IN_PROGRESS} or {@code TODO} task as {@code BLOCKED} (either {@code MANUAL} or
     * {@code AWAITING_USER_INPUT}).
     *
     * @param taskId task ID
     * @param agentId agent identifier
     * @param role agent role ({@code CODER}, {@code REVIEWER}, or {@code ORCHESTRATOR})
     * @param modelId authorized model ID
     * @param claimId active worker claim identifier
     * @param reason blocking explanation or question
     * @param awaitingUserInput optional flag; when {@code true}, sets {@link BlockedReason#AWAITING_USER_INPUT}
     * @return updated {@link Task}
     */
    @Tool( name = "block_task", description = "Mark a task as BLOCKED with an explanation. Set awaitingUserInput=true (or call request_user_input) when waiting on a human decision or answer." )
    public Task blockTask(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Agent instance ID." ) final String agentId,
            @ToolArg( description = "Agent role: CODER or REVIEWER with a matching active claim, or ORCHESTRATOR." ) final String role,
            @ToolArg( description = "Authorized model ID for the given role." ) final String modelId,
            @ToolArg( description = "Active claim ID required for CODER or REVIEWER." ) final Optional<String> claimId,
            @ToolArg( description = "Explanation of why the task is blocked (or question for the user)." ) final String reason,
            @ToolArg( description = "Optional flag: set true when blocked waiting on user input (defaults to false)." ) final Optional<Boolean> awaitingUserInput )
    {
        final BlockedReason blockedReason = Boolean.TRUE.equals( awaitingUserInput.orElse( false ) )
                ? BlockedReason.AWAITING_USER_INPUT
                : BlockedReason.MANUAL;
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final AgentRole parsedRole = parseRole( role );
            final String reporterId = requireTaskActor( id, agentId, parsedRole, modelId );
            return workflowService.blockTask(
                    id, agentId, parsedRole, modelId, claimId.map( TaskMcpTools::parseClaimId ).orElse( null ), blockedReason, reason, reporterId );
        } );
    }

    /**
     * Flags a task as {@code BLOCKED (AWAITING_USER_INPUT)} with a specific question or decision request so the
     * dashboard highlights it for the user immediately.
     *
     * @param taskId task ID
     * @param agentId agent identifier
     * @param role agent role ({@code CODER}, {@code REVIEWER}, or {@code ORCHESTRATOR})
     * @param modelId authorized model ID
     * @param claimId active worker claim identifier
     * @param question clear question, permission request, or decision needed from the user
     * @return updated {@link Task} in {@code BLOCKED (AWAITING_USER_INPUT)}
     */
    @Tool( name = "request_user_input", description = "Pause a task as BLOCKED (AWAITING_USER_INPUT) with a clear question so the dashboard highlights that the agent is waiting on user input." )
    public Task requestUserInput(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Agent instance ID." ) final String agentId,
            @ToolArg( description = "Agent role: CODER or REVIEWER with a matching active claim, or ORCHESTRATOR." ) final String role,
            @ToolArg( description = "Authorized model ID for the given role." ) final String modelId,
            @ToolArg( description = "Active claim ID required for CODER or REVIEWER." ) final Optional<String> claimId,
            @ToolArg( description = "Specific question, choice, or approval needed from the user." ) final String question )
    {
        return McpToolExecutor.run( () ->
        {
            final TaskId id = TaskId.parse( taskId );
            final AgentRole parsedRole = parseRole( role );
            final String reporterId = requireTaskActor( id, agentId, parsedRole, modelId );
            return workflowService.blockTask(
                    id, agentId, parsedRole, modelId, claimId.map( TaskMcpTools::parseClaimId ).orElse( null ), BlockedReason.AWAITING_USER_INPUT, question, reporterId );
        } );
    }

    /**
     * Cancels a non-terminal task as an authorized Orchestrator model, unlocking lower priority tiers if applicable.
     *
     * @param taskId task ID
     * @param agentId orchestrator agent identifier
     * @param modelId authorized orchestrator model ID
     * @param reason cancellation reason
     * @return cancellation result including any unlocked tier and auto-unblocked tasks
     */
    @Tool( name = "cancel_task", description = "Cancel a task as the configured ORCHESTRATOR model, unlocking the next priority tier if complete." )
    public TaskWorkflowService.TerminalTransitionResult cancelTask(
            @ToolArg( description = "Task ID." ) final String taskId,
            @ToolArg( description = "Orchestrator agent instance ID." ) final String agentId,
            @ToolArg( description = "Authorized ORCHESTRATOR model ID." ) final String modelId,
            @ToolArg( description = "Reason for cancelling the task." ) final String reason )
    {
        return McpToolExecutor.run( () ->
        {
            access.requireActor( agentId, AgentRole.ORCHESTRATOR, modelId );
            return workflowService.cancelTask(
                    TaskId.parse( taskId ), agentId, AgentRole.ORCHESTRATOR, modelId, reason );
        } );
    }

    /**
     * Returns the chronological audit trail of agent and human events for a task.
     *
     * @param taskId task ID
     * @return list of {@link TaskEvent}
     */
    @Tool( name = "get_task_events", description = "Retrieve the chronological progress and review history for a task." )
    public List<TaskEvent> getTaskEvents(
            @ToolArg( description = "Task ID." ) final String taskId )
    {
        return McpToolExecutor.run( () -> workflowService.getTaskEvents( TaskId.parse( taskId ) ) );
    }

    private static UUID parseClaimId( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "claimId must be a UUID" );
        }
        try
        {
            return UUID.fromString( raw );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException( "claimId must be a UUID" );
        }
    }

    private String requireTaskActor( final TaskId taskId, final String agentId, final AgentRole role, final String modelId )
    {
        if( role == AgentRole.ORCHESTRATOR )
        {
            return access.requireActor( agentId, role, modelId );
        }
        return access.requireWorker( workflowService.getTaskBlueprintId( taskId ), agentId, role, modelId );
    }

    private static AgentRole parseRole( final String raw )
    {
        if( raw == null || raw.isBlank() )
        {
            throw new DomainValidationException( "role must not be blank; expected ORCHESTRATOR, CODER, or REVIEWER" );
        }
        try
        {
            return AgentRole.valueOf( raw.trim().toUpperCase( Locale.ROOT ) );
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException(
                    "Invalid role '" + raw + "'. Expected ORCHESTRATOR, CODER, or REVIEWER." );
        }
    }
}
