package com.aidashboard.service;

import com.aidashboard.core.PriorityGatePolicy;
import com.aidashboard.core.TeamConfigPolicy;
import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.ModelDefinition;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanStatus;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.Project;
import com.aidashboard.domain.ProjectStatus;
import com.aidashboard.domain.ProjectSummary;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.domain.Task;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Manages top-level projects, automatically provisioning a default overview plan and project-level team configuration.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class ProjectService
{
    private static final String DEFAULT_PLAN_TITLE = "Overview plan";

    private final ProjectStore projectStore;
    private final PlanStore planStore;
    private final TaskStore taskStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final int defaultPriorityLevels;

    /**
     * Result returned when creating a project, its team config, and its default overview plan atomically.
     *
     * @param project created project
     * @param defaultPlan automatically provisioned default overview plan
     * @param team project-level team configuration
     */
    public record CreatedProject( Project project, OverviewPlan defaultPlan, TeamConfig team )
    {
    }

    /**
     * Creates a new {@link ProjectService}.
     *
     * @param projectStore project store; must not be {@code null}
     * @param planStore plan store; must not be {@code null}
     * @param taskStore task store; must not be {@code null}
     * @param modelCatalogStore model catalog store; must not be {@code null}
     * @param teamAssignmentStore team assignment store; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     * @param defaultPriorityLevels default number of priority tiers when omitted
     */
    @Inject
    public ProjectService(
            final ProjectStore projectStore,
            final PlanStore planStore,
            final TaskStore taskStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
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
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
        Priority.validateLevelCount( defaultPriorityLevels );
        this.defaultPriorityLevels = defaultPriorityLevels;
    }

    /**
     * Lists all projects with their team configuration, plan counts, completion metrics, and active priority tier.
     *
     * @return unmodifiable list of {@link ProjectSummary}
     */
    public List<ProjectSummary> listProjectSummaries()
    {
        final List<Project> projects = projectStore.findAll();
        final List<ProjectSummary> summaries = new ArrayList<>( projects.size() );
        for( final Project project : projects )
        {
            final TeamConfig team = TeamConfigPolicy.resolveEffective(
                    teamAssignmentStore.findByScope( TeamScopeType.PROJECT, project.id() ),
                    List.of() );
            final List<OverviewPlan> plans = planStore.findByProjectId( project.id() );
            final String defaultPlanId = plans.isEmpty() ? null : plans.getFirst().id();
            final List<Task> allTasks = taskStore.findByProjectId( project.id() );
            final int totalTasks = allTasks.size();
            final int completedTasks = ( int ) allTasks.stream()
                    .filter( task -> task.status().isTerminal() )
                    .count();
            final int completionPercent = totalTasks == 0
                    ? 0
                    : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );
            String activePriorityTier = null;
            if( defaultPlanId != null )
            {
                final List<Task> defaultPlanTasks = allTasks.stream()
                        .filter( task -> defaultPlanId.equals( task.planId() ) )
                        .toList();
                activePriorityTier = PriorityGatePolicy.activePriorityTier( defaultPlanTasks )
                        .map( Priority::label )
                        .orElse( null );
            }
            summaries.add( new ProjectSummary(
                    project,
                    team,
                    defaultPlanId,
                    plans.size(),
                    totalTasks,
                    completedTasks,
                    completionPercent,
                    activePriorityTier ) );
        }
        return List.copyOf( summaries );
    }

    /**
     * Loads a single project by identifier.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return the {@link Project}
     * @throws ResourceNotFoundException if the project does not exist
     */
    public Project getProject( final String projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        return projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
    }

    /**
     * Creates a project, persists its default team configuration, and creates its default overview plan atomically.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @param initialPlanTitle optional title for the default overview plan
     * @param initialPlanSummary optional Markdown summary for the default overview plan
     * @param priorityLevels optional priority level count ({@code 1..10}); uses configured default ({@code 3}) when {@code null}
     * @return {@link CreatedProject} containing the persisted project, default plan, and team config
     */
    public CreatedProject createProject(
            final String name,
            final String description,
            final String orchestratorModelId,
            final List<String> coderModelIds,
            final List<String> reviewerModelIds,
            final String initialPlanTitle,
            final String initialPlanSummary,
            final Integer priorityLevels )
    {
        final TeamConfig team = new TeamConfig( orchestratorModelId, coderModelIds, reviewerModelIds, false );
        final int resolvedLevels = Optional.ofNullable( priorityLevels ).orElse( defaultPriorityLevels );
        Priority.validateLevelCount( resolvedLevels );

        final Instant now = clock.instant();
        final String projectId = UUID.randomUUID().toString();
        final String planId = UUID.randomUUID().toString();
        final Project project = new Project(
                projectId,
                name,
                description,
                ProjectStatus.ACTIVE,
                now,
                now );
        final String planTitle = ( initialPlanTitle == null || initialPlanTitle.isBlank() )
                ? DEFAULT_PLAN_TITLE
                : initialPlanTitle.trim();
        final String planSummary = initialPlanSummary == null ? "" : initialPlanSummary;
        final OverviewPlan defaultPlan = new OverviewPlan(
                planId,
                projectId,
                planTitle,
                planSummary,
                PlanStatus.ACTIVE,
                resolvedLevels,
                true,
                now,
                now );

        final CreatedProject created = transactionBoundary.inTransaction( () ->
        {
            final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
            TeamConfigPolicy.validateAgainstCatalog( team, catalog );
            projectStore.insert( project );
            teamAssignmentStore.replaceForScope(
                    TeamScopeType.PROJECT,
                    projectId,
                    TeamConfigService.toAssignments( TeamScopeType.PROJECT, projectId, team, now ) );
            planStore.insert( defaultPlan );
            return new CreatedProject( project, defaultPlan, team );
        } );

        eventPublisher.publish( DashboardEvent.of(
                "project.updated",
                project.id(),
                defaultPlan.id(),
                null,
                "Created project '" + project.name() + "' with " + resolvedLevels + " priority levels",
                now ) );
        return created;
    }
}
