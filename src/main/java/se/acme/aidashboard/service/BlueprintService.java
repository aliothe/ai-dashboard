package se.acme.aidashboard.service;

import se.acme.aidashboard.core.ObservabilityPolicy;
import se.acme.aidashboard.core.PriorityGatePolicy;
import se.acme.aidashboard.core.TeamConfigPolicy;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintAttentionSummary;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintSnapshot;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.InvalidTaskTransitionException;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.domain.TeamScopeType;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.persistence.ModelCatalogStore;
import se.acme.aidashboard.persistence.ProjectStore;
import se.acme.aidashboard.persistence.TaskStore;
import se.acme.aidashboard.persistence.TeamAssignmentStore;
import se.acme.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Manages blueprints within projects, including configurable priority level counts, lifecycle transitions, and
 * snapshot assembly.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class BlueprintService
{
    private final ProjectStore projectStore;
    private final BlueprintStore blueprintStore;
    private final TaskStore taskStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TeamConfigService teamConfigService;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final int defaultPriorityLevels;
    private final Duration staleClaimThreshold;

    /**
     * Convenience constructor defaulting stale claim detection to 15 minutes.
     */
    public BlueprintService(
            final ProjectStore projectStore,
            final BlueprintStore blueprintStore,
            final TaskStore taskStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TeamConfigService teamConfigService,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock,
            final int defaultPriorityLevels )
    {
        this(
                projectStore,
                blueprintStore,
                taskStore,
                modelCatalogStore,
                teamAssignmentStore,
                teamConfigService,
                transactionBoundary,
                eventPublisher,
                clock,
                defaultPriorityLevels,
                15 );
    }

    /**
     * Creates a new {@link BlueprintService}.
     *
     * @param projectStore project store; must not be {@code null}
     * @param blueprintStore blueprint store; must not be {@code null}
     * @param taskStore task store; must not be {@code null}
     * @param modelCatalogStore model catalog store; must not be {@code null}
     * @param teamAssignmentStore team assignment store; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     * @param defaultPriorityLevels default priority tier count when omitted
     * @param staleClaimMinutes idle minutes before an active claimed task is marked stale
     */
    @Inject
    public BlueprintService(
            final ProjectStore projectStore,
            final BlueprintStore blueprintStore,
            final TaskStore taskStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TeamConfigService teamConfigService,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock,
            @ConfigProperty( name = "dashboard.default-priority-levels", defaultValue = "3" ) final int defaultPriorityLevels,
            @ConfigProperty( name = "dashboard.stale-claim-minutes", defaultValue = "15" ) final int staleClaimMinutes )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.blueprintStore = Objects.requireNonNull( blueprintStore, "blueprintStore must not be null" );
        this.taskStore = Objects.requireNonNull( taskStore, "taskStore must not be null" );
        this.modelCatalogStore = Objects.requireNonNull( modelCatalogStore, "modelCatalogStore must not be null" );
        this.teamAssignmentStore = Objects.requireNonNull( teamAssignmentStore, "teamAssignmentStore must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
        Priority.validateLevelCount( defaultPriorityLevels );
        this.defaultPriorityLevels = defaultPriorityLevels;
        this.staleClaimThreshold = Duration.ofMinutes( Math.max( 1, staleClaimMinutes ) );
    }

    /**
     * Lists all blueprints belonging to a project.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link Blueprint}
     * @throws ResourceNotFoundException if the project does not exist
     */
    public List<Blueprint> listBlueprints( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
        return blueprintStore.findByProjectId( projectId );
    }

    /**
     * Builds a read-only {@link BlueprintSnapshot} containing blueprint details, effective team config, priority lanes,
     * and human-attention observability alerts.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return immutable {@link BlueprintSnapshot}
     * @throws ResourceNotFoundException if the blueprint does not exist
     */
    public BlueprintSnapshot getBlueprintSnapshot( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Blueprint blueprint = blueprintStore.findById( blueprintId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
        final TeamConfig effectiveTeam = teamConfigService.resolveForBlueprint( blueprint );
        final List<Task> tasks = taskStore.findByBlueprintId( blueprintId );
        final List<TaskEvent> blueprintEvents = taskStore.findEventsByBlueprintId( blueprintId );
        final BlueprintAttentionSummary attention = ObservabilityPolicy.evaluateBlueprintAttention(
                blueprint, tasks, blueprintEvents, clock.instant(), staleClaimThreshold );
        return PriorityGatePolicy.buildBlueprintSnapshot( blueprint, effectiveTeam, tasks, attention );
    }

    /**
     * Creates an additional blueprint under an existing project starting in {@link BlueprintStatus#DRAFT}.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @param title blueprint title
     * @param summaryMarkdown blueprint architectural summary in Markdown
     * @param priorityLevels optional priority tier count ({@code 1..10}); defaults to configured default
     * @param orchestratorOverride optional orchestrator override
     * @param coderOverrides optional coder overrides
     * @param reviewerOverrides optional reviewer overrides
     * @return persisted {@link Blueprint}
     */
    public Blueprint createBlueprint(
            final ProjectId projectId,
            final String title,
            final String summaryMarkdown,
            final Integer priorityLevels,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides )
    {
        return createBlueprint(
                projectId,
                title,
                summaryMarkdown,
                priorityLevels,
                orchestratorOverride,
                coderOverrides,
                reviewerOverrides,
                false );
    }

    /**
     * Creates an additional blueprint under an existing project with optional per-blueprint model overrides.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @param title blueprint title
     * @param summaryMarkdown blueprint architectural summary in Markdown
     * @param priorityLevels optional priority tier count ({@code 1..10}); defaults to configured default
     * @param orchestratorOverride optional orchestrator override
     * @param coderOverrides optional coder overrides
     * @param reviewerOverrides optional reviewer overrides
     * @param startImmediately when {@code true}, starts in {@link BlueprintStatus#ACTIVE}; otherwise starts in {@link BlueprintStatus#DRAFT}
     * @return persisted {@link Blueprint}
     */
    public Blueprint createBlueprint(
            final ProjectId projectId,
            final String title,
            final String summaryMarkdown,
            final Integer priorityLevels,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides,
            final boolean startImmediately )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final int resolvedLevels = Optional.ofNullable( priorityLevels ).orElse( defaultPriorityLevels );
        Priority.validateLevelCount( resolvedLevels );

        final Instant now = clock.instant();
        final BlueprintId blueprintId = BlueprintId.random();
        final BlueprintStatus initialStatus = startImmediately ? BlueprintStatus.ACTIVE : BlueprintStatus.DRAFT;
        final Blueprint blueprint = new Blueprint(
                blueprintId,
                projectId,
                title,
                summaryMarkdown,
                initialStatus,
                resolvedLevels,
                false,
                now,
                now );

        final Blueprint saved = transactionBoundary.inTransaction( () ->
        {
            projectStore.findById( projectId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
            final List<TeamAssignment> overrides = TeamConfigService.buildOverrideAssignments(
                    blueprintId, orchestratorOverride, coderOverrides, reviewerOverrides, now );
            if( !overrides.isEmpty() )
            {
                final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                        TeamScopeType.PROJECT, projectId.value() );
                final TeamConfig effective = TeamConfigPolicy.resolveEffective( projectAssignments, overrides );
                final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
                TeamConfigPolicy.validateAgainstCatalog( effective, catalog );
            }
            blueprintStore.insert( blueprint );
            if( !overrides.isEmpty() )
            {
                teamAssignmentStore.replaceForScope( TeamScopeType.BLUEPRINT, blueprintId.value(), overrides );
            }
            return blueprint;
        } );

        eventPublisher.publish( DashboardEvent.of(
                "blueprint.updated",
                projectId,
                saved.id(),
                null,
                "Created blueprint '" + saved.title() + "' (" + saved.priorityLevels() + " priority levels)",
                now ) );
        return saved;
    }

    /**
     * Updates a blueprint's title, Markdown summary, status, or configured priority level count.
     *
     * <p>Decreasing {@code priorityLevels} is rejected if any task exists in a tier that would be removed.</p>
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param title optional new title
     * @param summaryMarkdown optional new summary Markdown
     * @param status optional new status
     * @param priorityLevels optional new priority level count ({@code 1..10})
     * @return updated {@link Blueprint}
     */
    public Blueprint updateBlueprint(
            final BlueprintId blueprintId,
            final String title,
            final String summaryMarkdown,
            final BlueprintStatus status,
            final Integer priorityLevels )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Instant now = clock.instant();
        final Blueprint updated = transactionBoundary.inTransaction( () ->
        {
            final Blueprint existing = blueprintStore.findById( blueprintId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
            final int nextLevels = priorityLevels != null ? priorityLevels : existing.priorityLevels();
            Priority.validateLevelCount( nextLevels );
            if( nextLevels < existing.priorityLevels() )
            {
                final List<Task> tasks = taskStore.findByBlueprintId( blueprintId );
                final boolean hasOutOfRangeTask = tasks.stream()
                        .anyMatch( task -> task.priority().rank() >= nextLevels );
                if( hasOutOfRangeTask )
                {
                    throw new DomainValidationException(
                            "Cannot reduce priorityLevels to " + nextLevels
                                    + " because existing tasks belong to tier P" + nextLevels + " or lower." );
                }
            }
            final Blueprint next = new Blueprint(
                    existing.id(),
                    existing.projectId(),
                    title != null ? title : existing.title(),
                    summaryMarkdown != null ? summaryMarkdown : existing.summaryMarkdown(),
                    status != null ? status : existing.status(),
                    nextLevels,
                    existing.defaultBlueprint(),
                    existing.createdAt(),
                    now );
            blueprintStore.update( next );
            return next;
        } );

        eventPublisher.publish( DashboardEvent.of(
                "blueprint.updated",
                updated.projectId(),
                updated.id(),
                null,
                "Updated blueprint '" + updated.title() + "'",
                now ) );
        return updated;
    }

    /**
     * Approves a {@link BlueprintStatus#DRAFT} blueprint, opening it to {@link BlueprintStatus#ACTIVE}.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return updated {@link Blueprint} in {@link BlueprintStatus#ACTIVE}
     */
    public Blueprint approveBlueprint( final BlueprintId blueprintId )
    {
        return transitionBlueprintStatus( blueprintId, BlueprintStatus.DRAFT, BlueprintStatus.ACTIVE, "Approved and started blueprint" );
    }

    /**
     * Pauses an {@link BlueprintStatus#ACTIVE} blueprint so agents stop claiming or progressing tasks until resumed.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return updated {@link Blueprint} in {@link BlueprintStatus#PAUSED}
     */
    public Blueprint pauseBlueprint( final BlueprintId blueprintId )
    {
        return transitionBlueprintStatus( blueprintId, BlueprintStatus.ACTIVE, BlueprintStatus.PAUSED, "Paused blueprint" );
    }

    /**
     * Resumes a {@link BlueprintStatus#PAUSED} blueprint back to {@link BlueprintStatus#ACTIVE}.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return updated {@link Blueprint} in {@link BlueprintStatus#ACTIVE}
     */
    public Blueprint resumeBlueprint( final BlueprintId blueprintId )
    {
        return transitionBlueprintStatus( blueprintId, BlueprintStatus.PAUSED, BlueprintStatus.ACTIVE, "Resumed blueprint" );
    }

    /**
     * Archives a blueprint so it becomes read-only and hidden from active views.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return updated {@link Blueprint} in {@link BlueprintStatus#ARCHIVED}
     */
    public Blueprint archiveBlueprint( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Instant now = clock.instant();
        final Blueprint updated = transactionBoundary.inTransaction( () ->
        {
            final Blueprint existing = blueprintStore.findById( blueprintId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
            if( existing.status() == BlueprintStatus.ARCHIVED )
            {
                return existing;
            }
            final Blueprint next = new Blueprint(
                    existing.id(),
                    existing.projectId(),
                    existing.title(),
                    existing.summaryMarkdown(),
                    BlueprintStatus.ARCHIVED,
                    existing.priorityLevels(),
                    existing.defaultBlueprint(),
                    existing.createdAt(),
                    now );
            blueprintStore.update( next );
            return next;
        } );
        eventPublisher.publish( DashboardEvent.of(
                "blueprint.updated",
                updated.projectId(),
                updated.id(),
                null,
                "Archived blueprint '" + updated.title() + "'",
                now ) );
        return updated;
    }

    private Blueprint transitionBlueprintStatus(
            final BlueprintId blueprintId,
            final BlueprintStatus expectedFrom,
            final BlueprintStatus targetStatus,
            final String summaryPrefix )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Instant now = clock.instant();
        final Blueprint updated = transactionBoundary.inTransaction( () ->
        {
            final Blueprint existing = blueprintStore.findById( blueprintId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
            if( existing.status() != expectedFrom )
            {
                throw new InvalidTaskTransitionException(
                        "Cannot transition blueprint '" + existing.title() + "' from " + existing.status()
                                + " to " + targetStatus + "; expected " + expectedFrom + "." );
            }
            final Blueprint next = new Blueprint(
                    existing.id(),
                    existing.projectId(),
                    existing.title(),
                    existing.summaryMarkdown(),
                    targetStatus,
                    existing.priorityLevels(),
                    existing.defaultBlueprint(),
                    existing.createdAt(),
                    now );
            blueprintStore.update( next );
            return next;
        } );
        eventPublisher.publish( DashboardEvent.of(
                "blueprint.updated",
                updated.projectId(),
                updated.id(),
                null,
                summaryPrefix + " '" + updated.title() + "'",
                now ) );
        return updated;
    }
}
