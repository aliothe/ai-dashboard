package se.acme.aidashboard.service;

import se.acme.aidashboard.core.PriorityGatePolicy;
import se.acme.aidashboard.core.TeamConfigPolicy;
import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.Project;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ProjectStatus;
import se.acme.aidashboard.domain.ProjectSummary;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskStatus;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Manages top-level projects, automatically provisioning a default blueprint and project-level team configuration.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class ProjectService
{
    private static final String DEFAULT_BLUEPRINT_TITLE = "Primary blueprint";

    private final ProjectStore projectStore;
    private final BlueprintStore blueprintStore;
    private final TaskStore taskStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final int defaultPriorityLevels;

    /**
     * Result returned when creating a project, its team config, and its default blueprint atomically.
     *
     * @param project created project
     * @param defaultBlueprint automatically provisioned default blueprint
     * @param team project-level team configuration
     */
    public record CreatedProject( Project project, Blueprint defaultBlueprint, TeamConfig team )
    {
    }

    /**
     * Creates a new {@link ProjectService}.
     *
     * @param projectStore project store; must not be {@code null}
     * @param blueprintStore blueprint store; must not be {@code null}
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
            final BlueprintStore blueprintStore,
            final TaskStore taskStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock,
            @ConfigProperty( name = "dashboard.default-priority-levels", defaultValue = "3" ) final int defaultPriorityLevels )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.blueprintStore = Objects.requireNonNull( blueprintStore, "blueprintStore must not be null" );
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
     * Lists all projects with their team configuration, blueprint counts, completion metrics, and active priority tier.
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
                    teamAssignmentStore.findByScope( TeamScopeType.PROJECT, project.id().value() ),
                    List.of() );
            final List<Blueprint> blueprints = blueprintStore.findByProjectId( project.id() );
            final BlueprintId defaultBlueprintId = blueprints.isEmpty() ? null : blueprints.getFirst().id();
            final List<Task> allTasks = taskStore.findByProjectId( project.id() );
            final int totalTasks = allTasks.size();
            final int completedTasks = ( int ) allTasks.stream()
                    .filter( task -> task.status().isTerminal() )
                    .count();
            final int completionPercent = totalTasks == 0
                    ? 0
                    : ( int ) Math.round( ( completedTasks * 100.0 ) / totalTasks );
            final int awaitingUserInputCount = ( int ) allTasks.stream()
                    .filter( task -> task.status() == TaskStatus.BLOCKED
                            && task.blockedReason() == BlockedReason.AWAITING_USER_INPUT )
                    .count();
            String activePriorityTier = null;
            if( defaultBlueprintId != null )
            {
                final List<Task> defaultTasks = allTasks.stream()
                        .filter( task -> defaultBlueprintId.equals( task.blueprintId() ) )
                        .toList();
                activePriorityTier = PriorityGatePolicy.activePriorityTier( defaultTasks )
                        .map( Priority::label )
                        .orElse( null );
            }
            summaries.add( new ProjectSummary(
                    project,
                    team,
                    defaultBlueprintId,
                    blueprints.size(),
                    totalTasks,
                    completedTasks,
                    completionPercent,
                    activePriorityTier,
                    awaitingUserInputCount ) );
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
    public Project getProject( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        return projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
    }

    /**
     * Creates a project, persists its default team configuration, and creates its default blueprint in
     * {@link BlueprintStatus#DRAFT} atomically.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @param initialBlueprintTitle optional title for the default blueprint
     * @param initialBlueprintSummary optional Markdown summary for the default blueprint
     * @param priorityLevels optional priority level count ({@code 1..10}); uses configured default ({@code 3}) when {@code null}
     * @return {@link CreatedProject} containing the persisted project, default blueprint, and team config
     */
    public CreatedProject createProject(
            final String name,
            final String description,
            final String orchestratorModelId,
            final List<String> coderModelIds,
            final List<String> reviewerModelIds,
            final String initialBlueprintTitle,
            final String initialBlueprintSummary,
            final Integer priorityLevels )
    {
        return createProject(
                name,
                description,
                orchestratorModelId,
                coderModelIds,
                reviewerModelIds,
                initialBlueprintTitle,
                initialBlueprintSummary,
                priorityLevels,
                false );
    }

    /**
     * Creates a project, persists its default team configuration, and creates its default blueprint atomically.
     *
     * @param name project name
     * @param description optional project description
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @param initialBlueprintTitle optional title for the default blueprint
     * @param initialBlueprintSummary optional Markdown summary for the default blueprint
     * @param priorityLevels optional priority level count ({@code 1..10}); uses configured default ({@code 3}) when {@code null}
     * @param startImmediately when {@code true}, starts the default blueprint in {@link BlueprintStatus#ACTIVE}; when
     *        {@code false}, creates it in {@link BlueprintStatus#DRAFT} awaiting human approval
     * @return {@link CreatedProject} containing the persisted project, default blueprint, and team config
     */
    public CreatedProject createProject(
            final String name,
            final String description,
            final String orchestratorModelId,
            final List<String> coderModelIds,
            final List<String> reviewerModelIds,
            final String initialBlueprintTitle,
            final String initialBlueprintSummary,
            final Integer priorityLevels,
            final boolean startImmediately )
    {
        final TeamConfig team = new TeamConfig( orchestratorModelId, coderModelIds, reviewerModelIds, false );
        final int resolvedLevels = Optional.ofNullable( priorityLevels ).orElse( defaultPriorityLevels );
        Priority.validateLevelCount( resolvedLevels );

        final Instant now = clock.instant();
        final ProjectId projectId = ProjectId.random();
        final BlueprintId blueprintId = BlueprintId.random();
        final Project project = new Project(
                projectId,
                name,
                description,
                ProjectStatus.ACTIVE,
                now,
                now );
        final String blueprintTitle = ( initialBlueprintTitle == null || initialBlueprintTitle.isBlank() )
                ? DEFAULT_BLUEPRINT_TITLE
                : initialBlueprintTitle.trim();
        final String blueprintSummary = initialBlueprintSummary == null ? "" : initialBlueprintSummary;
        final BlueprintStatus initialStatus = startImmediately ? BlueprintStatus.ACTIVE : BlueprintStatus.DRAFT;
        final Blueprint defaultBlueprint = new Blueprint(
                blueprintId,
                projectId,
                blueprintTitle,
                blueprintSummary,
                initialStatus,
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
                    projectId.value(),
                    TeamConfigService.toAssignments( TeamScopeType.PROJECT, projectId.value(), team, now ) );
            blueprintStore.insert( defaultBlueprint );
            return new CreatedProject( project, defaultBlueprint, team );
        } );

        eventPublisher.publish( DashboardEvent.of(
                "project.updated",
                project.id(),
                defaultBlueprint.id(),
                null,
                "Created project '" + project.name() + "' with " + resolvedLevels + " priority levels",
                now ) );
        return created;
    }
}
