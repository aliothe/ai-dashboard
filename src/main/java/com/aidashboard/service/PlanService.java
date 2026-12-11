package com.aidashboard.service;

import com.aidashboard.core.PriorityGatePolicy;
import com.aidashboard.core.TeamConfigPolicy;
import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.ModelDefinition;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanSnapshot;
import com.aidashboard.domain.PlanStatus;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.domain.Task;
import com.aidashboard.domain.TeamAssignment;
import com.aidashboard.domain.TeamConfig;
import com.aidashboard.domain.TeamScopeType;
import com.aidashboard.persistence.ModelCatalogStore;
import com.aidashboard.persistence.PlanStore;
import com.aidashboard.persistence.ProjectStore;
import com.aidashboard.persistence.TaskStore;
import com.aidashboard.persistence.TeamAssignmentStore;
import com.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages overview plans within projects, including configurable priority level counts and snapshot assembly.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class PlanService
{
    private final ProjectStore projectStore;
    private final PlanStore planStore;
    private final TaskStore taskStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TeamConfigService teamConfigService;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final int defaultPriorityLevels;

    /**
     * Creates a new {@link PlanService}.
     *
     * @param projectStore project store; must not be {@code null}
     * @param planStore plan store; must not be {@code null}
     * @param taskStore task store; must not be {@code null}
     * @param modelCatalogStore model catalog store; must not be {@code null}
     * @param teamAssignmentStore team assignment store; must not be {@code null}
     * @param teamConfigService team configuration service; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     * @param defaultPriorityLevels default priority tier count when omitted
     */
    @Inject
    public PlanService(
            final ProjectStore projectStore,
            final PlanStore planStore,
            final TaskStore taskStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TeamConfigService teamConfigService,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock,
            @ConfigProperty( name = "dashboard.default-priority-levels", defaultValue = "3" ) final int defaultPriorityLevels )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.planStore = Objects.requireNonNull( planStore, "planStore must not be null" );
        this.taskStore = Objects.requireNonNull( taskStore, "taskStore must not be null" );
        this.modelCatalogStore = Objects.requireNonNull( modelCatalogStore, "modelCatalogStore must not be null" );
        this.teamAssignmentStore = Objects.requireNonNull( teamAssignmentStore, "teamAssignmentStore must not be null" );
        this.teamConfigService = Objects.requireNonNull( teamConfigService, "teamConfigService must not be null" );
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
        Priority.validateLevelCount( defaultPriorityLevels );
        this.defaultPriorityLevels = defaultPriorityLevels;
    }

    /**
     * Lists all overview plans belonging to a project.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return unmodifiable list of {@link OverviewPlan}
     * @throws ResourceNotFoundException if the project does not exist
     */
    public List<OverviewPlan> listPlans( final String projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
        return planStore.findByProjectId( projectId );
    }

    /**
     * Builds a read-only {@link PlanSnapshot} containing plan details, effective team config, and priority lanes.
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @return immutable {@link PlanSnapshot}
     * @throws ResourceNotFoundException if the plan does not exist
     */
    public PlanSnapshot getPlanSnapshot( final String planId )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final OverviewPlan plan = planStore.findById( planId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Plan", planId ) );
        final TeamConfig effectiveTeam = teamConfigService.resolveForPlan( plan );
        final List<Task> tasks = taskStore.findByPlanId( planId );
        return PriorityGatePolicy.buildPlanSnapshot( plan, effectiveTeam, tasks );
    }

    /**
     * Creates an additional overview plan under an existing project with optional per-plan model overrides.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @param title plan title
     * @param summaryMarkdown overview plan description in Markdown
     * @param priorityLevels optional priority tier count ({@code 1..10}); defaults to configured default
     * @param orchestratorOverride optional orchestrator override
     * @param coderOverrides optional coder overrides
     * @param reviewerOverrides optional reviewer overrides
     * @return persisted {@link OverviewPlan}
     */
    public OverviewPlan createPlan(
            final String projectId,
            final String title,
            final String summaryMarkdown,
            final Integer priorityLevels,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final int resolvedLevels = Optional.ofNullable( priorityLevels ).orElse( defaultPriorityLevels );
        Priority.validateLevelCount( resolvedLevels );

        final Instant now = clock.instant();
        final String planId = UUID.randomUUID().toString();
        final OverviewPlan plan = new OverviewPlan(
                planId,
                projectId,
                title,
                summaryMarkdown,
                PlanStatus.ACTIVE,
                resolvedLevels,
                false,
                now,
                now );

        final OverviewPlan saved = transactionBoundary.inTransaction( () ->
        {
            projectStore.findById( projectId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
            final List<TeamAssignment> overrides = TeamConfigService.buildOverrideAssignments(
                    planId, orchestratorOverride, coderOverrides, reviewerOverrides, now );
            if( !overrides.isEmpty() )
            {
                final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                        TeamScopeType.PROJECT, projectId );
                final TeamConfig effective = TeamConfigPolicy.resolveEffective( projectAssignments, overrides );
                final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
                TeamConfigPolicy.validateAgainstCatalog( effective, catalog );
            }
            planStore.insert( plan );
            if( !overrides.isEmpty() )
            {
                teamAssignmentStore.replaceForScope( TeamScopeType.PLAN, planId, overrides );
            }
            return plan;
        } );

        eventPublisher.publish( DashboardEvent.of(
                "plan.updated",
                projectId,
                saved.id(),
                null,
                "Created plan '" + saved.title() + "' (" + saved.priorityLevels() + " priority levels)",
                now ) );
        return saved;
    }

    /**
     * Updates an overview plan's title, Markdown summary, status, or configured priority level count.
     *
     * <p>Decreasing {@code priorityLevels} is rejected if any task exists in a tier that would be removed.</p>
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @param title optional new title
     * @param summaryMarkdown optional new summary Markdown
     * @param status optional new status
     * @param priorityLevels optional new priority level count ({@code 1..10})
     * @return updated {@link OverviewPlan}
     */
    public OverviewPlan updatePlan(
            final String planId,
            final String title,
            final String summaryMarkdown,
            final PlanStatus status,
            final Integer priorityLevels )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final Instant now = clock.instant();
        final OverviewPlan updated = transactionBoundary.inTransaction( () ->
        {
            final OverviewPlan existing = planStore.findById( planId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Plan", planId ) );
            final int nextLevels = priorityLevels != null ? priorityLevels : existing.priorityLevels();
            Priority.validateLevelCount( nextLevels );
            if( nextLevels < existing.priorityLevels() )
            {
                final List<Task> tasks = taskStore.findByPlanId( planId );
                final boolean hasOutOfRangeTask = tasks.stream()
                        .anyMatch( task -> task.priority().rank() >= nextLevels );
                if( hasOutOfRangeTask )
                {
                    throw new DomainValidationException(
                            "Cannot reduce priorityLevels to " + nextLevels
                                    + " because existing tasks belong to tier P" + nextLevels + " or lower." );
                }
            }
            final OverviewPlan next = new OverviewPlan(
                    existing.id(),
                    existing.projectId(),
                    title != null ? title : existing.title(),
                    summaryMarkdown != null ? summaryMarkdown : existing.summaryMarkdown(),
                    status != null ? status : existing.status(),
                    nextLevels,
                    existing.defaultPlan(),
                    existing.createdAt(),
                    now );
            planStore.update( next );
            return next;
        } );

        eventPublisher.publish( DashboardEvent.of(
                "plan.updated",
                updated.projectId(),
                updated.id(),
                null,
                "Updated plan '" + updated.title() + "'",
                now ) );
        return updated;
    }
}
