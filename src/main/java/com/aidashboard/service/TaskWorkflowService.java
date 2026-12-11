package com.aidashboard.service;

import com.aidashboard.core.PriorityGatePolicy;
import com.aidashboard.core.TeamConfigPolicy;
import com.aidashboard.domain.AgentRole;
import com.aidashboard.domain.BlockedReason;
import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.InvalidTaskTransitionException;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.PriorityGateBlockedException;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.domain.Task;
import com.aidashboard.domain.TaskEvent;
import com.aidashboard.domain.TaskStatus;
import com.aidashboard.domain.TeamConfig;
import com.aidashboard.persistence.PlanStore;
import com.aidashboard.persistence.TaskStore;
import com.aidashboard.persistence.TransactionBoundary;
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
    private final PlanStore planStore;
    private final TaskStore taskStore;
    private final TeamConfigService teamConfigService;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * Creates a new {@link TaskWorkflowService}.
     *
     * @param planStore plan persistence store; must not be {@code null}
     * @param taskStore task persistence store; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param transactionBoundary atomic transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     */
    @Inject
    public TaskWorkflowService(
            final PlanStore planStore,
            final TaskStore taskStore,
            final TeamConfigService teamConfigService,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock )
    {
        this.planStore = Objects.requireNonNull( planStore, "planStore must not be null" );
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

    private record TxOutcome<T>( T value, List<DashboardEvent> events )
    {
    }

    /**
     * Adds a task to an overview plan and preempts any lower-priority {@code IN_PROGRESS} tasks to {@code BLOCKED}.
     *
     * @param planId owning overview plan identifier
     * @param actorId agent or human identifier creating the task
     * @param agentRole optional {@link AgentRole} when created by an agent; pass {@code null} for local human UI actions
     * @param modelId model identifier when {@code agentRole != null}
     * @param title task title
     * @param description task description
     * @param priority target priority tier
     * @return {@link CreateTaskResult} containing the new task and any preempted tasks
     */
    public CreateTaskResult createTask(
            final String planId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final String title,
            final String description,
            final Priority priority )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        requireNonBlank( actorId, "actorId" );
        Objects.requireNonNull( priority, "priority must not be null" );

        final Instant now = clock.instant();
        final TxOutcome<CreateTaskResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final OverviewPlan plan = requirePlan( planId );
            priority.validateWithin( plan.priorityLevels() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForPlan( plan );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }

            final List<Task> existingTasks = taskStore.findByPlanId( planId );
            final Task created = new Task(
                    UUID.randomUUID().toString(),
                    plan.id(),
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
                    UUID.randomUUID().toString(),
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
                    plan.projectId(),
                    plan.id(),
                    created.id(),
                    "Created " + priority.label() + " task '" + created.title() + "'",
                    now ) );

            final List<Task> preempted = preemptLowerPriorityTasks(
                    plan, created, existingTasks, actorId.trim(), agentRole, modelId, now, events );
            return new TxOutcome<>( new CreateTaskResult( created, preempted ), events );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Atomically claims the oldest eligible task in the active priority tier for a configured {@code CODER} or
     * {@code REVIEWER} model.
     *
     * @param planId overview plan identifier
     * @param agentId agent instance identifier
     * @param role {@link AgentRole#CODER} or {@link AgentRole#REVIEWER}
     * @param modelId model identifier presented by the agent
     * @return the claimed task, or {@link Optional#empty()} if no task is currently claimable in the active tier
     */
    public Optional<Task> claimNextTask(
            final String planId,
            final String agentId,
            final AgentRole role,
            final String modelId )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        requireNonBlank( agentId, "agentId" );
        Objects.requireNonNull( role, "role must not be null" );

        final Instant now = clock.instant();
        final TxOutcome<Optional<Task>> outcome = transactionBoundary.inTransaction( () ->
        {
            final OverviewPlan plan = requirePlan( planId );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, role, modelId );

            final List<Task> planTasks = taskStore.findByPlanId( planId );
            final Optional<Task> candidateOpt = PriorityGatePolicy.findNextClaimableTask( role, planTasks );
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
                        candidate.planId(),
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
                        candidate.version() + 1,
                        candidate.createdAt(),
                        now,
                        null );
                eventType = "CLAIMED_FOR_CODING";
                summary = agentId.trim() + " (" + modelId.trim() + ") claimed " + claimed.priority().label()
                        + " task '" + claimed.title() + "' for coding";
            }
            else
            {
                claimed = new Task(
                        candidate.id(),
                        candidate.planId(),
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
                        candidate.version() + 1,
                        candidate.createdAt(),
                        now,
                        null );
                eventType = "CLAIMED_FOR_REVIEW";
                summary = agentId.trim() + " (" + modelId.trim() + ") claimed " + claimed.priority().label()
                        + " task '" + claimed.title() + "' for review";
            }

            assertOptimisticUpdate( taskStore.update( claimed, candidate.version() ), claimed.id() );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    claimed.id(),
                    agentId.trim(),
                    role.name(),
                    modelId.trim(),
                    eventType,
                    summary,
                    claimed.progressPercent(),
                    "{}",
                    now ) );
            final DashboardEvent event = DashboardEvent.of(
                    "task.updated",
                    plan.projectId(),
                    plan.id(),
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
    public Task startTask( final String taskId, final String agentId, final String modelId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> planTasks = taskStore.findByPlanId( plan.id() );
            PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );

            if( existing.status() != TaskStatus.TODO )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot start task " + existing.id() + " from status " + existing.status() + "; expected TODO." );
            }

            final Task started = new Task(
                    existing.id(),
                    existing.planId(),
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
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( started, existing.version() ), started.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") started " + started.priority().label()
                    + " task '" + started.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    started.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "STARTED",
                    summary,
                    started.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    started,
                    List.of( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), started.id(), summary, now ) ) );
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
     * @param progressPercent completion percentage ({@code 0..100})
     * @param note progress update note
     * @return updated {@link Task}
     */
    public Task reportProgress(
            final String taskId,
            final String agentId,
            final String modelId,
            final int progressPercent,
            final String note )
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
            final OverviewPlan plan = requirePlan( existing.planId() );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> planTasks = taskStore.findByPlanId( plan.id() );
            if( existing.status() == TaskStatus.BLOCKED
                    && existing.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
            {
                PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );
            }
            if( existing.status() != TaskStatus.IN_PROGRESS )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot report progress on task " + existing.id() + " in status " + existing.status()
                                + "; expected IN_PROGRESS." );
            }
            PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );

            final String cleanNote = note == null ? "" : note.trim();
            final Task updated = new Task(
                    existing.id(),
                    existing.planId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.IN_PROGRESS,
                    BlockedReason.NONE,
                    progressPercent,
                    existing.coderAgent() != null ? existing.coderAgent() : agentId.trim(),
                    existing.coderModelId() != null ? existing.coderModelId() : modelId.trim(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanNote.isEmpty() ? existing.latestNote() : cleanNote,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( updated, existing.version() ), updated.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") reported " + progressPercent + "% on '"
                    + updated.title() + "'" + ( cleanNote.isEmpty() ? "" : ": " + cleanNote );
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    updated.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "PROGRESS",
                    cleanNote.isEmpty() ? "Progress updated to " + progressPercent + "%" : cleanNote,
                    progressPercent,
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    updated,
                    List.of( DashboardEvent.of( "task.progress", plan.projectId(), plan.id(), updated.id(), summary, now ) ) );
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
     * @param summaryNote summary of the implemented work
     * @return updated {@link Task} in {@link TaskStatus#IN_REVIEW}
     */
    public Task submitForReview(
            final String taskId,
            final String agentId,
            final String modelId,
            final String summaryNote )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.CODER, modelId );

            final List<Task> planTasks = taskStore.findByPlanId( plan.id() );
            if( existing.status() == TaskStatus.BLOCKED
                    && existing.blockedReason() == BlockedReason.PREEMPTED_BY_HIGHER_PRIORITY )
            {
                PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );
            }
            if( existing.status() != TaskStatus.IN_PROGRESS )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot submit task " + existing.id() + " for review from status " + existing.status()
                                + "; expected IN_PROGRESS." );
            }
            PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );

            final String cleanNote = summaryNote == null ? "" : summaryNote.trim();
            final Task submitted = new Task(
                    existing.id(),
                    existing.planId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.IN_REVIEW,
                    BlockedReason.NONE,
                    100,
                    existing.coderAgent() != null ? existing.coderAgent() : agentId.trim(),
                    existing.coderModelId() != null ? existing.coderModelId() : modelId.trim(),
                    null,
                    null,
                    cleanNote.isEmpty() ? existing.latestNote() : cleanNote,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( submitted, existing.version() ), submitted.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") submitted '" + submitted.title()
                    + "' for review";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    submitted.id(),
                    agentId.trim(),
                    AgentRole.CODER.name(),
                    modelId.trim(),
                    "SUBMITTED_FOR_REVIEW",
                    cleanNote.isEmpty() ? summary : cleanNote,
                    100,
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    submitted,
                    List.of( DashboardEvent.of(
                            "task.review_requested", plan.projectId(), plan.id(), submitted.id(), summary, now ) ) );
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
     * @param reviewNote optional approval note
     * @return {@link TerminalTransitionResult} containing the completed task and any unlocked/unblocked tasks
     */
    public TerminalTransitionResult approveTask(
            final String taskId,
            final String agentId,
            final String modelId,
            final String reviewNote )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );

        final Instant now = clock.instant();
        final TxOutcome<TerminalTransitionResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.REVIEWER, modelId );

            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot approve task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final List<Task> planTasksBefore = taskStore.findByPlanId( plan.id() );
            PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasksBefore );

            final String cleanNote = reviewNote == null ? "" : reviewNote.trim();
            final Task approved = new Task(
                    existing.id(),
                    existing.planId(),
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
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    now );
            assertOptimisticUpdate( taskStore.update( approved, existing.version() ), approved.id() );
            final String summary = agentId.trim() + " (" + modelId.trim() + ") approved " + approved.priority().label()
                    + " task '" + approved.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    approved.id(),
                    agentId.trim(),
                    AgentRole.REVIEWER.name(),
                    modelId.trim(),
                    "APPROVED",
                    cleanNote.isEmpty() ? summary : cleanNote,
                    100,
                    "{}",
                    now ) );

            final List<DashboardEvent> events = new ArrayList<>();
            events.add( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), approved.id(), summary, now ) );

            final TerminalTransitionResult result = handlePostTerminalUnlock(
                    plan, approved, planTasksBefore, now, events );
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
     * @param feedbackNote required explanation of requested changes
     * @return updated {@link Task} returned to {@link TaskStatus#TODO}
     */
    public Task requestChanges(
            final String taskId,
            final String agentId,
            final String modelId,
            final String feedbackNote )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( agentId, "agentId" );
        requireNonBlank( feedbackNote, "feedbackNote" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            final TeamConfig team = teamConfigService.resolveForPlan( plan );
            TeamConfigPolicy.assertAuthorized( team, AgentRole.REVIEWER, modelId );

            if( existing.status() != TaskStatus.IN_REVIEW )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot request changes on task " + existing.id() + " from status " + existing.status()
                                + "; expected IN_REVIEW." );
            }
            final List<Task> planTasks = taskStore.findByPlanId( plan.id() );
            PriorityGatePolicy.assertGateOpen( plan.id(), existing.id(), existing.priority(), planTasks );

            final String cleanFeedback = feedbackNote.trim();
            final Task returned = new Task(
                    existing.id(),
                    existing.planId(),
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
                    UUID.randomUUID().toString(),
                    returned.id(),
                    agentId.trim(),
                    AgentRole.REVIEWER.name(),
                    modelId.trim(),
                    "CHANGES_REQUESTED",
                    cleanFeedback,
                    returned.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    returned,
                    List.of( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), returned.id(), summary, now ) ) );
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
     * @param reason blocking explanation
     * @return updated {@link Task} in {@link TaskStatus#BLOCKED}
     */
    public Task blockTask(
            final String taskId,
            final String actorId,
            final AgentRole agentRole,
            final String modelId,
            final String reason )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );
        requireNonBlank( reason, "reason" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForPlan( plan );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }
            if( existing.status() != TaskStatus.IN_PROGRESS && existing.status() != TaskStatus.TODO )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot manually block task " + existing.id() + " from status " + existing.status() );
            }
            final String cleanReason = reason.trim();
            final Task blocked = new Task(
                    existing.id(),
                    existing.planId(),
                    existing.title(),
                    existing.description(),
                    existing.priority(),
                    TaskStatus.BLOCKED,
                    BlockedReason.MANUAL,
                    existing.progressPercent(),
                    existing.coderAgent(),
                    existing.coderModelId(),
                    existing.reviewerAgent(),
                    existing.reviewerModelId(),
                    cleanReason,
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( blocked, existing.version() ), blocked.id() );
            final String summary = actorId.trim() + " blocked '" + blocked.title() + "': " + cleanReason;
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    blocked.id(),
                    actorId.trim(),
                    agentRole == null ? "HUMAN" : agentRole.name(),
                    modelId,
                    "BLOCKED_MANUAL",
                    cleanReason,
                    blocked.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    blocked,
                    List.of( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), blocked.id(), summary, now ) ) );
        } );

        eventPublisher.publishAll( outcome.events() );
        return outcome.value();
    }

    /**
     * Unblocks a manually blocked task and returns it to {@code TODO}.
     *
     * @param taskId task identifier
     * @param actorId human or orchestrator identifier
     * @param note optional note explaining why the blocker is resolved
     * @return updated {@link Task} in {@link TaskStatus#TODO}
     */
    public Task unblockTaskManually( final String taskId, final String actorId, final String note )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<Task> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            if( existing.status() != TaskStatus.BLOCKED || existing.blockedReason() != BlockedReason.MANUAL )
            {
                throw new InvalidTaskTransitionException(
                        "Only tasks in BLOCKED (MANUAL) state can be manually unblocked; current state: "
                                + existing.status() + " (" + existing.blockedReason() + ")" );
            }
            final String cleanNote = ( note == null || note.isBlank() ) ? "Manually unblocked" : note.trim();
            final Task unblocked = new Task(
                    existing.id(),
                    existing.planId(),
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
                    existing.version() + 1,
                    existing.createdAt(),
                    now,
                    null );
            assertOptimisticUpdate( taskStore.update( unblocked, existing.version() ), unblocked.id() );
            final String summary = actorId.trim() + " manually unblocked '" + unblocked.title() + "'";
            taskStore.insertEvent( new TaskEvent(
                    UUID.randomUUID().toString(),
                    unblocked.id(),
                    actorId.trim(),
                    "HUMAN",
                    null,
                    "UNBLOCKED_MANUAL",
                    cleanNote,
                    unblocked.progressPercent(),
                    "{}",
                    now ) );
            return new TxOutcome<>(
                    unblocked,
                    List.of( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), unblocked.id(), summary, now ) ) );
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
    public CreateTaskResult reopenTask( final String taskId, final String actorId, final String reason )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        requireNonBlank( actorId, "actorId" );

        final Instant now = clock.instant();
        final TxOutcome<CreateTaskResult> outcome = transactionBoundary.inTransaction( () ->
        {
            final Task existing = requireTask( taskId );
            final OverviewPlan plan = requirePlan( existing.planId() );
            if( !existing.status().isTerminal() )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot reopen task " + existing.id() + " from non-terminal status " + existing.status() );
            }
            final List<Task> existingTasks = taskStore.findByPlanId( plan.id() );
            final String cleanReason = ( reason == null || reason.isBlank() ) ? "Reopened task" : reason.trim();
            final Task reopened = new Task(
                    existing.id(),
                    existing.planId(),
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
                    UUID.randomUUID().toString(),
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
            events.add( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), reopened.id(), summary, now ) );

            final List<Task> preempted = preemptLowerPriorityTasks(
                    plan, reopened, existingTasks, actorId.trim(), null, null, now, events );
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
            final String taskId,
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
            final OverviewPlan plan = requirePlan( existing.planId() );
            if( agentRole != null )
            {
                final TeamConfig team = teamConfigService.resolveForPlan( plan );
                TeamConfigPolicy.assertAuthorized( team, agentRole, modelId );
            }
            if( existing.status().isTerminal() )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot cancel task " + existing.id() + " because it is already " + existing.status() );
            }
            final List<Task> planTasksBefore = taskStore.findByPlanId( plan.id() );
            final String cleanReason = reason.trim();
            final Task cancelled = new Task(
                    existing.id(),
                    existing.planId(),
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
                    UUID.randomUUID().toString(),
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
            events.add( DashboardEvent.of( "task.updated", plan.projectId(), plan.id(), cancelled.id(), summary, now ) );

            final TerminalTransitionResult result = handlePostTerminalUnlock(
                    plan, cancelled, planTasksBefore, now, events );
            return new TxOutcome<>( result, events );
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
    public List<TaskEvent> getTaskEvents( final String taskId )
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

    private List<Task> preemptLowerPriorityTasks(
            final OverviewPlan plan,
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
                    running.planId(),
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
                    UUID.randomUUID().toString(),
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
                    plan.projectId(),
                    plan.id(),
                    blocked.id(),
                    blocked.priority().label() + " task '" + blocked.title() + "' moved to BLOCKED: " + note,
                    now ) );
            preempted.add( blocked );
        }
        return List.copyOf( preempted );
    }

    private TerminalTransitionResult handlePostTerminalUnlock(
            final OverviewPlan plan,
            final Task terminalTask,
            final List<Task> planTasksBefore,
            final Instant now,
            final List<DashboardEvent> events )
    {
        final Optional<Priority> activeBefore = PriorityGatePolicy.activePriorityTier( planTasksBefore );
        final List<Task> planTasksAfter = taskStore.findByPlanId( plan.id() );
        final Optional<Priority> activeAfter = PriorityGatePolicy.activePriorityTier( planTasksAfter );

        final boolean tierAdvanced = activeBefore.isPresent()
                && ( activeAfter.isEmpty() || activeAfter.get().rank() > activeBefore.get().rank() );

        final List<Task> toUnblock = PriorityGatePolicy.tasksToAutoUnblock( planTasksAfter );
        final List<Task> unblockedTasks = new ArrayList<>( toUnblock.size() );
        for( final Task preempted : toUnblock )
        {
            final String note = "Automatically unblocked after higher-priority tier "
                    + terminalTask.priority().label() + " completed";
            final Task restored = new Task(
                    preempted.id(),
                    preempted.planId(),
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
                    UUID.randomUUID().toString(),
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
                    plan.projectId(),
                    plan.id(),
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
                    ? "Priority tier " + activeAfter.get().label() + " unlocked on plan '" + plan.title() + "'"
                    : "All priority tiers completed on plan '" + plan.title() + "'";
            events.add( DashboardEvent.of(
                    "tier.unlocked",
                    plan.projectId(),
                    plan.id(),
                    terminalTask.id(),
                    unlockSummary,
                    now ) );
        }
        return new TerminalTransitionResult( terminalTask, unlockedTierLabel, unblockedTasks );
    }

    private OverviewPlan requirePlan( final String planId )
    {
        return planStore.findById( planId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Plan", planId ) );
    }

    private Task requireTask( final String taskId )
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

    private static void assertOptimisticUpdate( final boolean updated, final String taskId )
    {
        if( !updated )
        {
            throw new IllegalStateException(
                    "Concurrent modification detected while updating task " + taskId + "; please retry." );
        }
    }
}
