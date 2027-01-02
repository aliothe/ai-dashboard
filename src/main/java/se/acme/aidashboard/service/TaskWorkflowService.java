package se.acme.aidashboard.service;

import com.fasterxml.jackson.core.io.JsonStringEncoder;
import se.acme.aidashboard.core.PriorityGatePolicy;
import se.acme.aidashboard.core.TeamConfigPolicy;
import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.InvalidTaskTransitionException;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskEvidence;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.domain.TaskStatus;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.persistence.TaskStore;
import se.acme.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates transactional task lifecycle mutations while delegating priority-gate, preemption, auto-unblock, and
 * team-authorization decisions to the pure functional core.
 *
 * <p>All SSE events are published only after the enclosing SQLite transaction commits.</p>
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class TaskWorkflowService
{
    private final BlueprintStore blueprintStore;
    private final TaskStore taskStore;
    private final TeamConfigService teamConfigService;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * Creates a new {@link TaskWorkflowService}.
     *
     * @param blueprintStore blueprint persistence store; must not be {@code null}
     * @param taskStore task persistence store; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param transactionBoundary atomic transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     */
    @Inject
    public TaskWorkflowService(
            final BlueprintStore blueprintStore,
            final TaskStore taskStore,
            final TeamConfigService teamConfigService,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock )
    {
        this.blueprintStore = Objects.requireNonNull( blueprintStore, "blueprintStore must not be null" );
        this.taskStore = Objects.requireNonNull( taskStore, "taskStore must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
    }

    /**
     * Result returned when creating a task, including any lower-priority running tasks preempted to {@code BLOCKED}.
     *
     * @param task newly created task
     * @param preemptedTasks lower-priority tasks automatically moved to {@code BLOCKED}
     */
    public record CreateTaskResult( Task task, List<Task> preemptedTasks )
    {
        public CreateTaskResult
        {
            Objects.requireNonNull( task, "task must not be null" );
            preemptedTasks = List.copyOf( Objects.requireNonNull( preemptedTasks, "preemptedTasks must not be null" ) );
        }
    }

    /**
     * Result returned when completing or cancelling a task, including any newly unlocked tier and auto-unblocked tasks.
     *
     * @param task completed or cancelled task
     * @param unlockedPriorityTier newly active priority tier label if the gate advanced, or {@code null}
     * @param autoUnblockedTasks previously preempted tasks automatically returned to {@code TODO}
     */
    public record TerminalTransitionResult(
            Task task,
            String unlockedPriorityTier,
            List<Task> autoUnblockedTasks )
    {
        public TerminalTransitionResult
        {
            Objects.requireNonNull( task, "task must not be null" );
            autoUnblockedTasks = List.copyOf( Objects.requireNonNull( autoUnblockedTasks, "autoUnblockedTasks must not be null" ) );
        }
    }

    /**
     * Result returned when editing or reprioritizing a task, including any preemption or tier unlock side effects.
     *
     * @param task updated task
     * @param preemptedTasks lower-priority tasks moved to {@code BLOCKED} if promoted
     * @param unlockedPriorityTier newly active priority tier if demotion cleared a higher tier, or {@code null}
     * @param autoUnblockedTasks previously preempted tasks automatically returned to {@code TODO}
     */
    public record UpdateTaskResult(
            Task task,
            List<Task> preemptedTasks,
            String unlockedPriorityTier,
            List<Task> autoUnblockedTasks )
    {
        public UpdateTaskResult
        {
            Objects.requireNonNull( task, "task must not be null" );
            preemptedTasks = List.copyOf( Objects.requireNonNull( preemptedTasks, "preemptedTasks must not be null" ) );
            autoUnblockedTasks = List.copyOf( Objects.requireNonNull( autoUnblockedTasks, "autoUnblockedTasks must not be null" ) );
        }
    }

    private record TxOutcome<T>( T value, List<DashboardEvent> events )
    {
    }

    /**
     * Adds a task to a blueprint and preempts any lower-priority {@code IN_PROGRESS} tasks to {@code BLOCKED}.
     *
     * @param blueprintId owning blueprint identifier
     * @param actorId agent or human identifier creating the task
     * @param agentRole optional {@link AgentRole} when created by an agent; pass {@code null} for local human UI actions
     * @param modelId model identifier when {@code agentRole != null}
     * @param title task title
     * @param description task description
     * @param priority target priority tier
     * @return {@link CreateTaskResult} containing the new task and any preempted tasks
     */
    public CreateTaskResult createTask(
            final BlueprintId blueprintId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final String title,
            final String description,
            final Priority priority )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        requireNonBlank( actorId, "actorId" );
        Objects.requireNonNull( priority, "priority must not be null" );

        final Instant now = clock.instant();
        final TxOutcome<CreateTaskResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Blueprint blueprint = requireBlueprint( blueprintId );
            PriorityGatePolicy.assertBlueprintAllowsPlanning( blueprint );
            priority.validateWithin( blueprint.priorityLevels() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }

            final List<Task> existingTasks = taskStore.findByBlueprintId( blueprintId );
            final Task created = new Task(
                    TaskId.random(),
                    blueprint.id(),
                    title,
                    description,
                    priority,
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    0,
                    null,
                    null,
                    null,
                    null,
                    "",
                    1,
                    now,
                    now,
                    null );
            taskStore.insert( created );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    created.id(),
                    actorId.trim(),
                    agentRole == null ? "HUMAN" : agentRole.name(),
                    modelId,
                    "CREATED",
                    "Created " + priority.label() + " task: " + created.title(),
                    0,
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of(
                    "task.updated",
                    blueprint.projectId(),
                    blueprint.id(),
                    created.id(),
                    "Created " + priority.label() + " task '" + created.title() + "'",
                    now ) );

            final List<Task> preempted = preemptLowerPriorityTasks(
                    blueprint, created, existingTasks, actorId.trim(), agentRole, modelId, now, events );
            return new TxOutcome<>( new CreateTaskResult( created, preempted ), events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Atomically claims the oldest eligible task in the active priority tier for a configured {@code CODER} or
     * {@code REVIEWER} model.
     *
     * @param blueprintId blueprint identifier
     * @param agentId agent instance identifier
     * @param role {@link AgentRole#CODER} or {@link AgentRole#REVIEWER}
     * @param modelId model identifier presented by the agent
     * @return the claimed task, or {@link Optional#empty()} if no task is currently claimable in the active tier
     */
    public Optional<Task> claimNextTask(
            final BlueprintId blueprintId,
            final String agentId,
            final AgentRole role,
            final String modelId )
    {
        return claimNextTask( blueprintId, agentId, role, modelId, null );
    }

    /**
     * Atomically claims the oldest eligible task in the active priority tier for a configured {@code CODER} or
     * {@code REVIEWER} model.
     *
     * @param blueprintId blueprint identifier
     * @param agentId agent instance identifier
     * @param role {@link AgentRole#CODER} or {@link AgentRole#REVIEWER}
     * @param modelId model identifier presented by the agent
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return the claimed task, or {@link Optional#empty()} if no task is currently claimable in the active tier
     */
    public Optional<Task> claimNextTask(
            final BlueprintId blueprintId,
            final String agentId,
            final AgentRole role,
            final String modelId,
            final String reporterId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        requireNonBlank( agentId, "agentId" );
        Objects.requireNonNull( role, "role must not be null" );

        final Instant now = clock.instant();
        final TxOutcome<Optional<Task>> outcome = transactionBoundary.inTransaction( () ->
        {
            final Blueprint blueprint = requireBlueprint( blueprintId );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, role, modelId );

            final List<Task> blueprintTasks = taskStore.findByBlueprintId( blueprintId );
            final Optional<Task> candidateOpt = PriorityGatePolicy.findNextClaimableTask( role, agentId, blueprintTasks );
            if( candidateOpt.isEmpty() )
            {
                return new TxOutcome<>( Optional.empty(), List.of() );
            }

            final Task candidate = candidateOpt.get();
            final Task claimed;
            final String eventType;
            final String summary;
            if( role == AgentRole.CODER )
            {
                claimed = new Task(
                        candidate.id(),
                        candidate.blueprintId(),
                        candidate.title(),
                        candidate.description(),
                        candidate.priority(),
                        TaskStatus.IN_PROGRESS,
                        BlockedReason.NONE,
                        candidate.progressPercent(),
                        agentId.trim(),
                        modelId.trim(),
                        candidate.reviewerAgent(),
                        candidate.reviewerModelId(),
                        candidate.latestNote(),
                        candidate.evidence(),
                        candidate.version() + 1,
                        candidate.createdAt(),
                        now,
                        null,
                        UUID.randomUUID() );
                eventType = "CLAIMED_FOR_CODING";
                summary = agentId.trim() + " (" + modelId.trim() + ") claimed " + claimed.priority().label()
                        + " task '" + claimed.title() + "' for coding";
            }
            else
            {
                TaskClaimPolicy.requireIndependentReviewer( candidate, agentId );
                claimed = new Task(
                        candidate.id(),
                        candidate.blueprintId(),
                        candidate.title(),
                        candidate.description(),
                        candidate.priority(),
                        TaskStatus.IN_REVIEW,
                        BlockedReason.NONE,
                        candidate.progressPercent(),
                        candidate.coderAgent(),
                        candidate.coderModelId(),
                        agentId.trim(),
                        modelId.trim(),
                        candidate.latestNote(),
                        candidate.evidence(),
                        candidate.version() + 1,
                        candidate.createdAt(),
                        now,
                        null,
                        UUID.randomUUID() );
                eventType = "CLAIMED_FOR_REVIEW";
                summary = agentId.trim() + " (" + modelId.trim() + ") claimed " + claimed.priority().label()
                        + " task '" + claimed.title() + "' for review";
            }

            assertOptimisticUpdate( taskStore.update( claimed, candidate.version() ), claimed.id() );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    claimed.id(),
                    agentId.trim(),
                    role.name(),
                    modelId.trim(),
                    eventType,
                    summary,
                    claimed.progressPercent(),
                    reporterMetadata( agentId, reporterId ),
                    now ) );
            final DashboardEvent event = DashboardEvent.of(
                    "task.updated",
                    blueprint.projectId(),
                    blueprint.id(),
                    claimed.id(),
                    summary,
                    now );
            return new TxOutcome<>( Optional.of( claimed ), List.of( event ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Starts a specific {@code TODO} task for an authorized {@code CODER} model after verifying the priority gate.
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @return updated {@link Task} in {@link TaskStatus#IN_PROGRESS}
     */
    public Task startTask( final TaskId taskId, final String agentId, final String modelId )
    {
        return startTask( taskId, agentId, modelId, null );
    }

    /**
     * Starts a specific {@code TODO} task for an authorized {@code CODER} model after verifying the priority gate.
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return updated {@link Task} in {@link TaskStatus#IN_PROGRESS}
     */
    public Task startTask(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> blueprintTasks = taskStore.findByBlueprintId( blueprint.id() );
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );

            if( existing.status() != TaskStatus.TODO )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot start task " + existing.id() + " from status " + existing.status() + "; expected TODO." );
            }

            final Task started = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.IN_PROGRESS,
                    BlockedReason.NONE,
                    existing.progressPercent(),
                    agentId.trim(),
                    modelId.trim(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    existing.latestNote(),
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null,
                    UUID.randomUUID() );
            assertOptimisticUpdate( taskStore.update( started, existing.version() ), started.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") started " + started.priority().label()
                    + " task '" + started.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    started.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "STARTED",
                    summary,
                    started.progressPercent(),
                    reporterMetadata( agentId, reporterId ),
                    now ) );
            return new TxOutcome<>(
                    started,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), started.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Records incremental progress and a status note for an {@code IN_PROGRESS} task by an authorized {@code CODER}.
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param claimId active worker claim identifier
     * @param progressPercent completion percentage ({@code 0..100})
     * @param note progress update note
     * @return updated {@link Task}
     */
    public Task reportProgress(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final int progressPercent,
            final String note )
    {
        return reportProgress( taskId, agentId, modelId, claimId, progressPercent, note, null );
    }

    /**
     * Records incremental progress and a status note for an {@code IN_PROGRESS} task by an authorized {@code CODER}.
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param claimId active worker claim identifier
     * @param progressPercent completion percentage ({@code 0..100})
     * @param note progress update note
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return updated {@link Task}
     */
    public Task reportProgress(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final int progressPercent,
            final String note,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );
        if( progressPercent < 0 || progressPercent > 100 )
        {
            throw new DomainValidationException( "progressPercent must be between 0 and 100, got: " + progressPercent );
        }

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> blueprintTasks = taskStore.findByBlueprintId( blueprint.id() );
            if( existing.status() == TaskStatus.BLOCKED
                    && existing.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
            {
                PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );
            }
            if( existing.status() != TaskStatus.IN_PROGRESS )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot report progress on task " + existing.id() + " in status " + existing.status()
                                + "; expected IN_PROGRESS." );
            }
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );
            TaskClaimPolicy.requireOwner( existing, AgentRole.CODER, agentId, modelId, claimId );

            final String cleanNote = note == null ? "" : note.trim();
            final Task updated = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.IN_PROGRESS,
                    BlockedReason.NONE,
                    progressPercent,
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanNote.isEmpty() ? existing.latestNote() : cleanNote,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null,
                    existing.claimId() );
            assertOptimisticUpdate( taskStore.update( updated, existing.version() ), updated.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") reported " + progressPercent + "% on '"
                    + updated.title() + "'" + ( cleanNote.isEmpty() ? "" : ": " + cleanNote );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    updated.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "PROGRESS",
                    cleanNote.isEmpty() ? "Progress updated to " + progressPercent + "%" : cleanNote,
                    progressPercent,
                    reporterMetadata( agentId, reporterId ),
                    now ) );
            return new TxOutcome<>(
                    updated,
                    List.of( DashboardEvent.of( "task.progress", blueprint.projectId(), blueprint.id(), updated.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Submits an {@code IN_PROGRESS} task for review by a configured {@code REVIEWER} model.
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param claimId active worker claim identifier
     * @param summaryNote summary of the implemented work
     * @return updated {@link Task} in {@link TaskStatus#IN_REVIEW}
     */
    public Task submitForReview(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String summaryNote )
    {
        return submitForReview( taskId, agentId, modelId, claimId, summaryNote, TaskEvidence.empty() );
    }

    /**
     * Submits an {@code IN_PROGRESS} task for review by a configured {@code REVIEWER} model with optional structured
     * work evidence (branch/commit, changed files, test summary, diff summary).
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param claimId active worker claim identifier
     * @param summaryNote summary of the implemented work
     * @param evidence optional structured work evidence
     * @return updated {@link Task} in {@link TaskStatus#IN_REVIEW}
     */
    public Task submitForReview(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String summaryNote,
            final TaskEvidence evidence )
    {
        return submitForReview( taskId, agentId, modelId, claimId, summaryNote, evidence, null );
    }

    /**
     * Submits an {@code IN_PROGRESS} task for review by a configured {@code REVIEWER} model with optional structured
     * work evidence (branch/commit, changed files, test summary, diff summary).
     *
     * @param taskId task identifier
     * @param agentId coding agent identifier
     * @param modelId coding model identifier
     * @param claimId active worker claim identifier
     * @param summaryNote summary of the implemented work
     * @param evidence optional structured work evidence
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return updated {@link Task} in {@link TaskStatus#IN_REVIEW}
     */
    public Task submitForReview(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String summaryNote,
            final TaskEvidence evidence,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TaskEvidence resolvedEvidence = ( evidence == null || evidence.isEmpty() ) ? null : evidence;
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> blueprintTasks = taskStore.findByBlueprintId( blueprint.id() );
            if( existing.status() == TaskStatus.BLOCKED
                    && existing.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
            {
                PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );
            }
            if( existing.status() != TaskStatus.IN_PROGRESS )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot submit task " + existing.id() + " for review from status " + existing.status()
                                + "; expected IN_PROGRESS." );
            }
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );
            TaskClaimPolicy.requireOwner( existing, AgentRole.CODER, agentId, modelId, claimId );

            final String cleanNote = summaryNote == null ? "" : summaryNote.trim();
            final Task submitted = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.IN_REVIEW,
                    BlockedReason.NONE,
                    100,
                    existing.coderAgent(),
                    existing.coderModelId(),
                    null,
                    null,
                    cleanNote.isEmpty() ? existing.latestNote() : cleanNote,
                    resolvedEvidence != null ? resolvedEvidence : existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( submitted, existing.version() ), submitted.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") submitted '" + submitted.title()
                    + "' for review";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    submitted.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "SUBMITTED_FOR_REVIEW",
                    cleanNote.isEmpty() ? summary : cleanNote,
                    100,
                    reporterMetadata( agentId, reporterId ),
                    now ) );
            return new TxOutcome<>(
                    submitted,
                    List.of( DashboardEvent.of(
                            "task.review_requested", blueprint.projectId(), blueprint.id(), submitted.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Approves an {@code IN_REVIEW} task as a configured {@code REVIEWER} model, unlocking lower tiers and
     * auto-unblocking preempted tasks when the active tier completes.
     *
     * @param taskId task identifier
     * @param agentId reviewer agent identifier
     * @param modelId reviewer model identifier
     * @param claimId active worker claim identifier
     * @param reviewNote optional approval note
     * @return {@link TerminalTransitionResult} containing the completed task and any unlocked/unblocked tasks
     */
    public TerminalTransitionResult approveTask(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String reviewNote )
    {
        return approveTask( taskId, agentId, modelId, claimId, reviewNote, null );
    }

    /**
     * Approves an {@code IN_REVIEW} task as a configured {@code REVIEWER} model, unlocking lower tiers and
     * auto-unblocking preempted tasks when the active tier completes.
     *
     * @param taskId task identifier
     * @param agentId reviewer agent identifier
     * @param modelId reviewer model identifier
     * @param claimId active worker claim identifier
     * @param reviewNote optional approval note
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return {@link TerminalTransitionResult} containing the completed task and any unlocked/unblocked tasks
     */
    public TerminalTransitionResult approveTask(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String reviewNote,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TxOutcome<TerminalTransitionResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.REVIEWER, modelId );

            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot approve task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final List<Task> blueprintTasksBefore = taskStore.findByBlueprintId( blueprint.id() );
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasksBefore );
            TaskClaimPolicy.requireOwner( existing, AgentRole.REVIEWER, agentId, modelId, claimId );

            final String cleanNote = reviewNote == null ? "" : reviewNote.trim();
            final Task approved = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.DONE,
                    BlockedReason.NONE,
                    100,
                    existing.coderAgent(),
                    existing.coderModelId(),
                    agentId.trim(),
                    modelId.trim(),
                    cleanNote.isEmpty() ? existing.latestNote() : cleanNote,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    now );
            assertOptimisticUpdate( taskStore.update( approved, existing.version() ), approved.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") approved " + approved.priority().label()
                    + " task '" + approved.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    approved.id(),
                    agentId.trim(),
                    AgentRole.REVIEWER.name(),
                    modelId.trim(),
                    "APPROVED",
                    cleanNote.isEmpty() ? summary : cleanNote,
                    100,
                    reporterMetadata( agentId, reporterId ),
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), approved.id(), summary, now ) );

            final TerminalTransitionResult result = handlePostTerminalUnlock(
                    blueprint, approved, blueprintTasksBefore, now, events );
            return new TxOutcome<>( result, events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Rejects an {@code IN_REVIEW} task as a configured {@code REVIEWER} model, returning it to {@code TODO} with
     * actionable feedback while keeping the priority gate closed.
     *
     * @param taskId task identifier
     * @param agentId reviewer agent identifier
     * @param modelId reviewer model identifier
     * @param claimId active worker claim identifier
     * @param feedbackNote required explanation of requested changes
     * @return updated {@link Task} returned to {@link TaskStatus#TODO}
     */
    public Task requestChanges(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String feedbackNote )
    {
        return requestChanges( taskId, agentId, modelId, claimId, feedbackNote, null );
    }

    /**
     * Rejects an {@code IN_REVIEW} task as a configured {@code REVIEWER} model, returning it to {@code TODO} with
     * actionable feedback while keeping the priority gate closed.
     *
     * @param taskId task identifier
     * @param agentId reviewer agent identifier
     * @param modelId reviewer model identifier
     * @param claimId active worker claim identifier
     * @param feedbackNote required explanation of requested changes
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return updated {@link Task} returned to {@link TaskStatus#TODO}
     */
    public Task requestChanges(
            final TaskId taskId,
            final String agentId,
            final String modelId,
            final UUID claimId,
            final String feedbackNote,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );
        requireNonBlank( feedbackNote, "feedbackNote" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
            final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.REVIEWER, modelId );

            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot request changes on task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final List<Task> blueprintTasks = taskStore.findByBlueprintId( blueprint.id() );
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasks );
            TaskClaimPolicy.requireOwner( existing, AgentRole.REVIEWER, agentId, modelId, claimId );

            final String cleanFeedback = feedbackNote.trim();
            final Task returned = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    null,
                    null,
                    cleanFeedback,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( returned, existing.version() ), returned.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") requested changes on '"
                    + returned.title() + "': " + cleanFeedback;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    returned.id(),
                    agentId.trim(),
                    AgentRole.REVIEWER.name(),
                    modelId.trim(),
                    "CHANGES_REQUESTED",
                    cleanFeedback,
                    returned.progressPercent(),
                    reporterMetadata( agentId, reporterId ),
                    now ) );
            return new TxOutcome<>(
                    returned,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), returned.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Marks a {@code TODO} or {@code IN_PROGRESS} task as manually {@code BLOCKED}.
     *
     * @param taskId task identifier
     * @param actorId agent or human identifier
     * @param agentRole optional agent role ({@code null} for human UI actions)
     * @param modelId model identifier when {@code agentRole != null}
     * @param claimId active worker claim identifier for a Coder or Reviewer
     * @param reason blocking explanation
     * @return updated {@link Task} in {@link TaskStatus#BLOCKED}
     */
    public Task blockTask(
            final TaskId taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final UUID claimId,
            final String reason )
    {
        return blockTask( taskId, actorId, agentRole, modelId, claimId, BlockedReason.MANUAL, reason );
    }

    /**
     * Marks a non-terminal task as {@code BLOCKED} with either {@link BlockedReason#MANUAL} or
     * {@link BlockedReason#AWAITING_USER_INPUT}.
     *
     * @param taskId task identifier
     * @param actorId agent or human identifier
     * @param agentRole optional agent role ({@code null} for human UI actions)
     * @param modelId model identifier when {@code agentRole != null}
     * @param claimId active worker claim identifier for a Coder or Reviewer
     * @param blockedReason {@link BlockedReason#MANUAL} or {@link BlockedReason#AWAITING_USER_INPUT}
     * @param reason blocking explanation or question for the user
     * @return updated {@link Task} in {@link TaskStatus#BLOCKED}
     */
    public Task blockTask(
            final TaskId taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final UUID claimId,
            final BlockedReason blockedReason,
            final String reason )
    {
        return blockTask( taskId, actorId, agentRole, modelId, claimId, blockedReason, reason, null );
    }

    /**
     * Marks a non-terminal task as {@code BLOCKED} with either {@link BlockedReason#MANUAL} or
     * {@link BlockedReason#AWAITING_USER_INPUT}.
     *
     * @param taskId task identifier
     * @param actorId agent or human identifier
     * @param agentRole optional agent role ({@code null} for human UI actions)
     * @param modelId model identifier when {@code agentRole != null}
     * @param claimId active worker claim identifier for a Coder or Reviewer
     * @param blockedReason {@link BlockedReason#MANUAL} or {@link BlockedReason#AWAITING_USER_INPUT}
     * @param reason blocking explanation or question for the user
     * @param reporterId authenticated principal identifier, or {@code null} for a local caller
     * @return updated {@link Task} in {@link TaskStatus#BLOCKED}
     */
    public Task blockTask(
            final TaskId taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final UUID claimId,
            final BlockedReason blockedReason,
            final String reason,
            final String reporterId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        Objects.requireNonNull( blockedReason, "blockedReason must not be null" );
        if( !blockedReason.requiresHumanAttention() )
        {
            throw new DomainValidationException(
                    "blockedReason must be MANUAL or AWAITING_USER_INPUT, got: " + blockedReason );
        }
        requireNonBlank( actorId, "actorId" );
        requireNonBlank( reason, "reason" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }
            if( agentRole == AgentRole.CODER || agentRole == AgentRole.REVIEWER )
            {
                PriorityGatePolicy.assertBlueprintActiveForExecution( blueprint );
                TaskClaimPolicy.requireOwner( existing, agentRole, actorId, modelId, claimId );
            }
            final boolean allowedSource = existing.status() == TaskStatus.IN_PROGRESS
                    || existing.status() == TaskStatus.TODO
                    || ( ( blockedReason == BlockedReason.AWAITING_USER_INPUT || agentRole == AgentRole.REVIEWER )
                            && existing.status() == TaskStatus.IN_REVIEW );
            if( !allowedSource )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot block task " + existing.id() + " with reason " + blockedReason
                                + " from status " + existing.status() );
            }
            final String cleanReason = reason.trim();
            final Task blocked = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.BLOCKED,
                    blockedReason,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanReason,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( blocked, existing.version() ), blocked.id() );
            final boolean awaitingUser = blockedReason == BlockedReason.AWAITING_USER_INPUT;
            final String summary = awaitingUser
                    ? actorId.trim() + " is waiting on user input for '" + blocked.title() + "': " + cleanReason
                    : actorId.trim() + " blocked '" + blocked.title() + "': " + cleanReason;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    blocked.id(),
                    actorId.trim(),
                    agentRole == null ? "HUMAN" : agentRole.name(),
                    modelId,
                    awaitingUser ? "AWAITING_USER_INPUT" : "BLOCKED_MANUAL",
                    cleanReason,
                    blocked.progressPercent(),
                    reporterMetadata( actorId, reporterId ),
                    now ) );
            return new TxOutcome<>(
                    blocked,
                    List.of( DashboardEvent.of(
                            awaitingUser ? "task.awaiting_user_input" : "task.updated",
                            blueprint.projectId(),
                            blueprint.id(),
                            blocked.id(),
                            summary,
                            now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Unblocks a manually blocked or user-input-blocked task and returns it to {@code TODO}.
     *
     * @param taskId task identifier
     * @param actorId human or orchestrator identifier
     * @param note optional answer or note explaining why the blocker is resolved
     * @return updated {@link Task} in {@link TaskStatus#TODO}
     */
    public Task unblockTaskManually( final TaskId taskId, final String actorId, final String note )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( existing.status() != TaskStatus.BLOCKED || !existing.blockedReason().requiresHumanAttention() )
            {
                throw new InvalidTaskTransitionException(
                        "Only tasks in BLOCKED (MANUAL or AWAITING_USER_INPUT) state can be unblocked; current state: "
                                + existing.status() + " (" + existing.blockedReason() + ")" );
            }
            final boolean wasAwaitingInput = existing.blockedReason() == BlockedReason.AWAITING_USER_INPUT;
            final String cleanNote = ( note == null || note.isBlank() )
                    ? ( wasAwaitingInput ? "User input provided" : "Manually unblocked" )
                    : note.trim();
            final Task unblocked = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanNote,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( unblocked, existing.version() ), unblocked.id() );
            final String summary = wasAwaitingInput
                    ? actorId.trim() + " answered user-input request on '" + unblocked.title() + "'"
                    : actorId.trim() + " manually unblocked '" + unblocked.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    unblocked.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    wasAwaitingInput ? "USER_INPUT_PROVIDED" : "UNBLOCKED_MANUAL",
                    cleanNote,
                    unblocked.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    unblocked,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), unblocked.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Reopens a terminal ({@code DONE} or {@code CANCELLED}) task to {@code TODO}, preempting any running
     * lower-priority {@code IN_PROGRESS} tasks to {@code BLOCKED}.
     *
     * @param taskId task identifier
     * @param actorId human or orchestrator identifier
     * @param reason reason for reopening
     * @return {@link CreateTaskResult} containing the reopened task and any preempted lower-priority tasks
     */
    public CreateTaskResult reopenTask( final TaskId taskId, final String actorId, final String reason )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<CreateTaskResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( !existing.status().isTerminal() )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot reopen task " + existing.id() + " from non-terminal status " + existing.status() );
            }
            final List<Task> existingTasks = taskStore.findByBlueprintId( blueprint.id() );
            final String cleanReason = ( reason == null || reason.isBlank() ) ? "Reopened task" : reason.trim();
            final Task reopened = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    0,
                    existing.coderAgent(),
                    existing.coderModelId(),
                    null,
                    null,
                    cleanReason,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( reopened, existing.version() ), reopened.id() );
            final String summary = actorId.trim() + " reopened " + reopened.priority().label()
                    + " task '" + reopened.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    reopened.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    "REOPENED",
                    cleanReason,
                    0,
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), reopened.id(), summary, now ) );

            final List<Task> preempted = preemptLowerPriorityTasks(
                    blueprint, reopened, existingTasks, actorId.trim(), null, null, now, events );
            return new TxOutcome<>( new CreateTaskResult( reopened, preempted ), events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Cancels a non-terminal task, triggering priority-tier unlock and automatic unblocking of preempted tasks if
     * it was the last open task in its tier.
     *
     * @param taskId task identifier
     * @param actorId agent or human identifier
     * @param agentRole optional agent role ({@code null} for human UI actions)
     * @param modelId model identifier when {@code agentRole != null}
     * @param reason cancellation reason
     * @return {@link TerminalTransitionResult} containing the cancelled task and any unlocked/unblocked tasks
     */
    public TerminalTransitionResult cancelTask(
            final TaskId taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final String reason )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );
        requireNonBlank( reason, "reason" );

        final Instant now = clock.instant();
        final TxOutcome<TerminalTransitionResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }
            if( existing.status().isTerminal() )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot cancel task " + existing.id() + " because it is already " + existing.status() );
            }
            final List<Task> blueprintTasksBefore = taskStore.findByBlueprintId( blueprint.id() );
            final String cleanReason = reason.trim();
            final Task cancelled = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.CANCELLED,
                    BlockedReason.NONE,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanReason,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    now );
            assertOptimisticUpdate( taskStore.update( cancelled, existing.version() ), cancelled.id() );
            final String summary = actorId.trim() + " cancelled " + cancelled.priority().label()
                    + " task '" + cancelled.title() + "': " + cleanReason;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    cancelled.id(),
                    actorId.trim(),
                    agentRole == null ? "HUMAN" : agentRole.name(),
                    modelId,
                    "CANCELLED",
                    cleanReason,
                    cancelled.progressPercent(),
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), cancelled.id(), summary, now ) );

            final TerminalTransitionResult result = handlePostTerminalUnlock(
                    blueprint, cancelled, blueprintTasksBefore, now, events );
            return new TxOutcome<>( result, events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Updates a task's title, description, or priority tier while preserving priority-gate invariants.
     *
     * <p>Promoting a non-terminal task above running lower-priority tasks preempts them to {@code BLOCKED}. Demoting
     * a task out of the active tier triggers automatic tier unlocking and unblocking of preempted tasks if no other
     * higher-priority tasks remain open.</p>
     *
     * @param taskId task identifier
     * @param actorId human or orchestrator identifier
     * @param agentRole optional {@link AgentRole} ({@code null} for local human UI actions)
     * @param modelId model identifier when {@code agentRole != null}
     * @param title optional new title
     * @param description optional new description
     * @param newPriority optional new priority tier
     * @return {@link UpdateTaskResult} containing the updated task and any preemption/unlock effects
     */
    public UpdateTaskResult updateTask(
            final TaskId taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final String title,
            final String description,
            final Priority newPriority )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<UpdateTaskResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            PriorityGatePolicy.assertBlueprintAllowsPlanning( blueprint );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForBlueprint( blueprint );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }

            final Priority targetPriority = newPriority != null ? newPriority : existing.priority();
            targetPriority.validateWithin( blueprint.priorityLevels() );
            final boolean priorityChanged = !targetPriority.equals( existing.priority() );
            if( priorityChanged && existing.status().isTerminal() )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot change priority of terminal task " + existing.id() + " (" + existing.status() + ")." );
            }

            final List<Task> blueprintTasksBefore = taskStore.findByBlueprintId( blueprint.id() );
            final List<Task> otherTasks = blueprintTasksBefore.stream()
                    .filter( t -> !t.id().equals( existing.id() ) )
                    .toList();

            TaskStatus nextStatus = existing.status();
            BlockedReason nextBlockedReason = existing.blockedReason();
            String nextNote = existing.latestNote();
            if( priorityChanged && existing.status() == TaskStatus.IN_PROGRESS
                    && !PriorityGatePolicy.blockingTasksFor( targetPriority, otherTasks ).isEmpty() )
            {
                nextStatus = TaskStatus.BLOCKED;
                nextBlockedReason = BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY;
                nextNote = "Moved to BLOCKED after reprioritization to " + targetPriority.label()
                        + " while higher-priority tasks remain open";
            }

            final Task updated = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    title != null ? title : existing.title(),
                    description != null ? description : existing.description(),
                    targetPriority,
                    nextStatus,
                    nextBlockedReason,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    nextNote,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    existing.completedAt(),
                    nextStatus == existing.status() ? existing.claimId() : null );
            assertOptimisticUpdate( taskStore.update( updated, existing.version() ), updated.id() );

            final String changeMsg = priorityChanged
                    ? "Updated task '" + updated.title() + "' (priority " + existing.priority().label()
                            + " -> " + updated.priority().label() + ")"
                    : "Updated task '" + updated.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    updated.id(),
                    actorId.trim(),
                    agentRole == null ? "HUMAN" : agentRole.name(),
                    modelId,
                    priorityChanged ? "REPRIORITIZED" : "UPDATED",
                    changeMsg,
                    updated.progressPercent(),
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), updated.id(), changeMsg, now ) );

            List<Task> preempted = List.of();
            String unlockedTier = null;
            List<Task> autoUnblocked = List.of();
            if( priorityChanged && !updated.status().isTerminal() )
            {
                if( targetPriority.isHigherThan( existing.priority() ) )
                {
                    preempted = preemptLowerPriorityTasks(
                            blueprint, updated, otherTasks, actorId.trim(), agentRole, modelId, now, events );
                }
                else
                {
                    final TerminalTransitionResult unlock = handlePostTerminalUnlock(
                            blueprint, updated, blueprintTasksBefore, now, events );
                    unlockedTier = unlock.unlockedPriorityTier();
                    autoUnblocked = unlock.autoUnblockedTasks();
                }
            }
            return new TxOutcome<>( new UpdateTaskResult( updated, preempted, unlockedTier, autoUnblocked ), events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Appends a human guidance comment to a task so agents see the instructions in {@code latestNote} and
     * {@code get_task_events}.
     *
     * @param taskId task identifier
     * @param actorId human identifier
     * @param comment guidance note; must not be blank
     * @return updated {@link Task}
     */
    public Task addHumanComment( final TaskId taskId, final String actorId, final String comment )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );
        requireNonBlank( comment, "comment" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            final String cleanComment = comment.trim();
            final Task updated = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    existing.status(),
                    existing.blockedReason(),
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanComment,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    existing.completedAt(),
                    existing.claimId() );
            assertOptimisticUpdate( taskStore.update( updated, existing.version() ), updated.id() );
            final String summary = actorId.trim() + " added guidance on '" + updated.title() + "': " + cleanComment;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    updated.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    "HUMAN_GUIDANCE",
                    cleanComment,
                    updated.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    updated,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), updated.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Releases a wedged or crashed agent claim on an {@code IN_PROGRESS} or assigned {@code IN_REVIEW} task without
     * losing task history.
     *
     * @param taskId task identifier
     * @param actorId human identifier
     * @param reason optional explanation for releasing the claim
     * @return updated {@link Task}
     */
    public Task releaseClaim( final TaskId taskId, final String actorId, final String reason )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            final String cleanReason = ( reason == null || reason.isBlank() )
                    ? "Claim released by user"
                    : reason.trim();

            final Task released;
            final String eventType;
            if( existing.status() == TaskStatus.IN_PROGRESS )
            {
                released = new Task(
                        existing.id(),
                        existing.blueprintId(),
                        existing.title(),
                        existing.description(),
                        existing.priority(),
                        TaskStatus.TODO,
                        BlockedReason.NONE,
                        existing.progressPercent(),
                        null,
                        null,
                        existing.reviewerAgent(),
                        existing.reviewerModelId(),
                        cleanReason,
                        existing.evidence(),
                        existing.version() + 1,
                        existing.createdAt(),
                        now,
                        null );
                eventType = "CLAIM_RELEASED";
            }
            else if( existing.status() == TaskStatus.IN_REVIEW && existing.reviewerAgent() != null )
            {
                released = new Task(
                        existing.id(),
                        existing.blueprintId(),
                        existing.title(),
                        existing.description(),
                        existing.priority(),
                        TaskStatus.IN_REVIEW,
                        BlockedReason.NONE,
                        existing.progressPercent(),
                        existing.coderAgent(),
                        existing.coderModelId(),
                        null,
                        null,
                        cleanReason,
                        existing.evidence(),
                        existing.version() + 1,
                        existing.createdAt(),
                        now,
                        null );
                eventType = "REVIEW_CLAIM_RELEASED";
            }
            else
            {
                throw new InvalidTaskTransitionException(
                        "Cannot release claim on task " + existing.id()
                                + " unless it is IN_PROGRESS or an assigned IN_REVIEW task." );
            }

            assertOptimisticUpdate( taskStore.update( released, existing.version() ), released.id() );
            final String summary = actorId.trim() + " released claim on '" + released.title() + "': " + cleanReason;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    released.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    eventType,
                    cleanReason,
                    released.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    released,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), released.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Approves an {@code IN_REVIEW} task directly as a human reviewer while preserving strict priority gating and
     * automatic tier unlocking.
     *
     * @param taskId task identifier
     * @param actorId human identifier
     * @param reviewNote optional approval note
     * @return {@link TerminalTransitionResult}
     */
    public TerminalTransitionResult approveTaskAsHuman(
            final TaskId taskId,
            final String actorId,
            final String reviewNote )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<TerminalTransitionResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot approve task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final List<Task> blueprintTasksBefore = taskStore.findByBlueprintId( blueprint.id() );
            PriorityGatePolicy.assertGateOpen( blueprint.id(), existing.id(), existing.priority(), blueprintTasksBefore );

            final String cleanNote = ( reviewNote == null || reviewNote.isBlank() )
                    ? "Approved by human reviewer"
                    : reviewNote.trim();
            final Task approved = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.DONE,
                    BlockedReason.NONE,
                    100,
                    existing.coderAgent(),
                    existing.coderModelId(),
                    actorId.trim(),
                    null,
                    cleanNote,
                    existing.evidence(),
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    now );
            assertOptimisticUpdate( taskStore.update( approved, existing.version() ), approved.id() );
            final String summary = actorId.trim() + " approved " + approved.priority().label()
                    + " task '" + approved.title() + "' as human reviewer";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    approved.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    "APPROVED",
                    cleanNote,
                    100,
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), approved.id(), summary, now ) );
            final TerminalTransitionResult result = handlePostTerminalUnlock(
                    blueprint, approved, blueprintTasksBefore, now, events );
            return new TxOutcome<>( result, events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Requests changes on an {@code IN_REVIEW} task directly as a human reviewer, returning it to {@code TODO} with
     * actionable feedback.
     *
     * @param taskId task identifier
     * @param actorId human identifier
     * @param feedbackNote required explanation of requested changes
     * @return updated {@link Task} returned to {@link TaskStatus#TODO}
     */
    public Task requestChangesAsHuman(
            final TaskId taskId,
            final String actorId,
            final String feedbackNote )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );
        requireNonBlank( feedbackNote, "feedbackNote" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final Blueprint blueprint = requireBlueprint( existing.blueprintId() );
            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot request changes on task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final String cleanFeedback = feedbackNote.trim();
            final Task returned = new Task(
                    existing.id(),
                    existing.blueprintId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    null,
                    null,
                    cleanFeedback,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( returned, existing.version() ), returned.id() );
            final String summary = actorId.trim() + " requested changes on '" + returned.title() + "': " + cleanFeedback;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    returned.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    "CHANGES_REQUESTED",
                    cleanFeedback,
                    returned.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    returned,
                    List.of( DashboardEvent.of( "task.updated", blueprint.projectId(), blueprint.id(), returned.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Returns the chronological audit trail for a task.
     *
     * @param taskId task identifier; must not be {@code null}
     * @return unmodifiable list of {@link TaskEvent}
     */
    public List<TaskEvent> getTaskEvents( final TaskId taskId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireTask( taskId );
        return taskStore.findEventsByTaskId( taskId );
    }

    /**
     * Returns the most recent task events across all projects for the dashboard activity feed.
     *
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent} ordered newest first
     */
    public List<TaskEvent> getRecentEvents( final int limit )
    {
        return taskStore.findRecentEvents( limit );
    }

    /**
     * Returns the most recent task events belonging to {@code projectId} ordered newest first.
     *
     * @param projectId project identifier; must not be {@code null}
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     */
    public List<TaskEvent> getRecentEventsByProject( final ProjectId projectId, final int limit )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        return taskStore.findRecentEventsByProjectId( projectId, limit );
    }

    /**
     * Returns the most recent task events belonging to {@code blueprintId} ordered newest first.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param limit maximum number of events to return
     * @return unmodifiable list of {@link TaskEvent}
     * @throws ResourceNotFoundException if the blueprint does not exist
     */
    public List<TaskEvent> getRecentEventsByBlueprint( final BlueprintId blueprintId, final int limit )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        requireBlueprint( blueprintId );
        return taskStore.findRecentEventsByBlueprintId( blueprintId, limit );
    }

    private List<Task> preemptLowerPriorityTasks(
            final Blueprint blueprint,
            final Task incomingTask,
            final List<Task> existingTasks,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final Instant now,
            final List<DashboardEvent> events )
    {
        final List<Task> candidates = PriorityGatePolicy.tasksToPreempt( incomingTask.priority(), existingTasks );
        if( candidates.isEmpty() )
        {
            return List.of();
        }
        final List<Task> preempted = new ArrayList<>( candidates.size() );
        for( final Task running : candidates )
        {
            final String note = "Preempted by higher-priority " + incomingTask.priority().label()
                    + " task '" + incomingTask.title() + "' (" + incomingTask.id() + ")";
            final Task blocked = new Task(
                    running.id(),
                    running.blueprintId(),
                    running.title(),
                    running.description(),
                    running.priority(),
                    TaskStatus.BLOCKED,
                    BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY,
                    running.progressPercent(),
                    running.coderAgent(),
                    running.coderModelId(),
                    running.reviewerAgent(),
                    running.reviewerModelId(),
                    note,
                    running.version() + 1,
                    running.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( blocked, running.version() ), blocked.id() );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    blocked.id(),
                    actorId,
                    agentRole == null ? "SYSTEM" : agentRole.name(),
                    modelId,
                    "PREEMPTED",
                    note,
                    blocked.progressPercent(),
                    "{\"preemptingTaskId\":\"" + incomingTask.id() + "\"}",
                    now ) );
            events.add( DashboardEvent.of(
                    "task.preempted",
                    blueprint.projectId(),
                    blueprint.id(),
                    blocked.id(),
                    blocked.priority().label() + " task '" + blocked.title() + "' moved to BLOCKED: " + note,
                    now ) );
            preempted.add( blocked );
        }
        return List.copyOf( preempted );
    }

    private TerminalTransitionResult handlePostTerminalUnlock(
            final Blueprint blueprint,
            final Task terminalTask,
            final List<Task> blueprintTasksBefore,
            final Instant now,
            final List<DashboardEvent> events )
    {
        final Optional<Priority> activeBefore = PriorityGatePolicy.activePriorityTier( blueprintTasksBefore );
        final List<Task> blueprintTasksAfter = taskStore.findByBlueprintId( blueprint.id() );
        final Optional<Priority> activeAfter = PriorityGatePolicy.activePriorityTier( blueprintTasksAfter );

        final boolean tierAdvanced = activeBefore.isPresent()
                && ( activeAfter.isEmpty() || activeAfter.get().rank() > activeBefore.get().rank() );

        final List<Task> toUnblock = PriorityGatePolicy.tasksToAutoUnblock( blueprintTasksAfter );
        final List<Task> unblockedTasks = new ArrayList<>( toUnblock.size() );
        for( final Task preempted : toUnblock )
        {
            final String note = "Automatically unblocked after higher-priority tier "
                    + terminalTask.priority().label() + " completed";
            final Task restored = new Task(
                    preempted.id(),
                    preempted.blueprintId(),
                    preempted.title(),
                    preempted.description(),
                    preempted.priority(),
                    TaskStatus.TODO,
                    BlockedReason.NONE,
                    preempted.progressPercent(),
                    preempted.coderAgent(),
                    preempted.coderModelId(),
                    preempted.reviewerAgent(),
                    preempted.reviewerModelId(),
                    note,
                    preempted.version() + 1,
                    preempted.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( restored, preempted.version() ), restored.id() );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID(),
                    restored.id(),
                    "system",
                    "SYSTEM",
                    null,
                    "AUTO_UNBLOCKED",
                    note,
                    restored.progressPercent(),
                    "{}",
                    now ) );
            events.add( DashboardEvent.of(
                    "task.updated",
                    blueprint.projectId(),
                    blueprint.id(),
                    restored.id(),
                    restored.priority().label() + " task '" + restored.title() + "' returned to TODO",
                    now ) );
            unblockedTasks.add( restored );
        }

        String unlockedTierLabel = null;
        if( tierAdvanced )
        {
            unlockedTierLabel = activeAfter.map( Priority::label ).orElse( "ALL_COMPLETE" );
            final String unlockSummary = activeAfter.isPresent()
                    ? "Priority tier " + activeAfter.get().label() + " unlocked on blueprint '" + blueprint.title() + "'"
                    : "All priority tiers completed on blueprint '" + blueprint.title() + "'";
            events.add( DashboardEvent.of(
                    "tier.unlocked",
                    blueprint.projectId(),
                    blueprint.id(),
                    terminalTask.id(),
                    unlockSummary,
                    now ) );
        }
        return new TerminalTransitionResult( terminalTask, unlockedTierLabel, unblockedTasks );
    }

    private Blueprint requireBlueprint( final BlueprintId blueprintId )
    {
        return blueprintStore.findById( blueprintId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
    }

    /**
     * Finds the blueprint that owns a task.
     *
     * @param taskId task identifier
     * @return owning blueprint identifier
     * @throws ResourceNotFoundException if the task does not exist
     */
    public BlueprintId getTaskBlueprintId( final TaskId taskId )
    {
        return requireTask( taskId ).blueprintId();
    }

    private static String reporterMetadata( final String agentId, final String reporterId )
    {
        if( reporterId == null || reporterId.equals( agentId ) )
        {
            return "{}";
        }
        final char[] encoded = JsonStringEncoder.getInstance().quoteAsString( reporterId );
        return "{\"reporterId\":\"" + new String( encoded ) + "\"}";
    }

    private Task requireTask( final TaskId taskId )
    {
        return taskStore.findById( taskId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Task", taskId ) );
    }

    private static void requireNonBlank( final String value, final String fieldName )
    {
        if( value == null || value.isBlank() )
        {
            throw new DomainValidationException( fieldName + " must not be blank" );
        }
    }

    private static void assertOptimisticUpdate( final boolean updated, final TaskId taskId )
    {
        if( !updated )
        {
            throw new IllegalStateException(
                    "Concurrent modification detected while updating task " + taskId + "; please retry." );
        }
    }
}
