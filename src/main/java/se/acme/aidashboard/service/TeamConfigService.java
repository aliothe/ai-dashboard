package se.acme.aidashboard.service;

import se.acme.aidashboard.core.TeamConfigPolicy;
import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintTeamConfig;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.domain.TeamScopeType;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.persistence.ModelCatalogStore;
import se.acme.aidashboard.persistence.ProjectStore;
import se.acme.aidashboard.persistence.TeamAssignmentStore;
import se.acme.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Manages project-level team configurations and optional per-blueprint model overrides.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class TeamConfigService
{
    private final ProjectStore projectStore;
    private final BlueprintStore blueprintStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * Creates a new {@link TeamConfigService}.
     *
     * @param projectStore project persistence store; must not be {@code null}
     * @param blueprintStore blueprint persistence store; must not be {@code null}
     * @param modelCatalogStore model catalog store; must not be {@code null}
     * @param teamAssignmentStore team assignment store; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     */
    @Inject
    public TeamConfigService(
            final ProjectStore projectStore,
            final BlueprintStore blueprintStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.blueprintStore = Objects.requireNonNull( blueprintStore, "blueprintStore must not be null" );
        this.modelCatalogStore = Objects.requireNonNull( modelCatalogStore, "modelCatalogStore must not be null" );
        this.teamAssignmentStore = Objects.requireNonNull( teamAssignmentStore, "teamAssignmentStore must not be null" );
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
    }

    /**
     * Resolves the default team configuration for a project.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return immutable {@link TeamConfig}
     * @throws ResourceNotFoundException if the project does not exist
     */
    public TeamConfig getProjectTeam( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
        final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                TeamScopeType.PROJECT, projectId.value() );
        return TeamConfigPolicy.resolveEffective( projectAssignments, List.of() );
    }

    /**
     * Resolves the effective team configuration for a blueprint, applying any blueprint-level overrides.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return immutable effective {@link TeamConfig}
     * @throws ResourceNotFoundException if the blueprint does not exist
     */
    public TeamConfig getEffectiveBlueprintTeam( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Blueprint blueprint = blueprintStore.findById( blueprintId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
        return resolveForBlueprint( blueprint );
    }

    /**
     * Returns the resolved effective team, owning project defaults, and explicit per-role overrides for a blueprint.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return immutable {@link BlueprintTeamConfig}
     * @throws ResourceNotFoundException if the blueprint does not exist
     */
    public BlueprintTeamConfig getBlueprintTeamDetails( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Blueprint blueprint = blueprintStore.findById( blueprintId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
        final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                TeamScopeType.PROJECT, blueprint.projectId().value() );
        final List<TeamAssignment> blueprintOverrides = teamAssignmentStore.findByScope(
                TeamScopeType.BLUEPRINT, blueprint.id().value() );
        return TeamConfigPolicy.buildBlueprintTeamConfig( projectAssignments, blueprintOverrides );
    }

    /**
     * Checks whether a blueprint defines one or more role-level team overrides.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return {@code true} if at least one blueprint-scoped team assignment exists
     */
    public boolean hasBlueprintOverride( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        return !teamAssignmentStore.findByScope( TeamScopeType.BLUEPRINT, blueprintId.value() ).isEmpty();
    }

    /**
     * Replaces the default team configuration on a project.
     *
     * @param projectId project identifier; must not be {@code null}
     * @param orchestratorModelId single orchestrator model ID
     * @param coderModelIds one or more coder model IDs
     * @param reviewerModelIds one or more reviewer model IDs
     * @return the persisted {@link TeamConfig}
     */
    public TeamConfig setProjectTeam(
            final ProjectId projectId,
            final String orchestratorModelId,
            final List<String> coderModelIds,
            final List<String> reviewerModelIds )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final TeamConfig desired = new TeamConfig( orchestratorModelId, coderModelIds, reviewerModelIds, false );
        final Instant now = clock.instant();
        final TeamConfig saved = transactionBoundary.inTransaction( () ->
        {
            projectStore.findById( projectId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
            final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
            TeamConfigPolicy.validateAgainstCatalog( desired, catalog );
            teamAssignmentStore.replaceForScope(
                    TeamScopeType.PROJECT,
                    projectId.value(),
                    toAssignments( TeamScopeType.PROJECT, projectId.value(), desired, now ) );
            return desired;
        } );
        eventPublisher.publish( DashboardEvent.of(
                "team.updated",
                projectId,
                null,
                null,
                "Updated project team (orchestrator=" + saved.orchestratorModelId() + ")",
                now ) );
        return saved;
    }

    /**
     * Sets optional per-blueprint overrides for one or more roles; any {@code null} or empty role inherits project
     * defaults.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @param orchestratorOverride optional orchestrator model override
     * @param coderOverrides optional coder model overrides
     * @param reviewerOverrides optional reviewer model overrides
     * @return the resolved effective {@link TeamConfig} for the blueprint
     */
    public TeamConfig setBlueprintTeamOverride(
            final BlueprintId blueprintId,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final Instant now = clock.instant();
        final record UpdateResult( ProjectId projectId, TeamConfig effectiveTeam )
        {
        }
        final UpdateResult result = transactionBoundary.inTransaction( () ->
        {
            final Blueprint blueprint = blueprintStore.findById( blueprintId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Blueprint", blueprintId ) );
            final List<TeamAssignment> overrides = buildOverrideAssignments(
                    blueprint.id(), orchestratorOverride, coderOverrides, reviewerOverrides, now );
            final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                    TeamScopeType.PROJECT, blueprint.projectId().value() );
            final TeamConfig effective = TeamConfigPolicy.resolveEffective( projectAssignments, overrides );
            final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
            TeamConfigPolicy.validateAgainstCatalog( effective, catalog );
            teamAssignmentStore.replaceForScope( TeamScopeType.BLUEPRINT, blueprint.id().value(), overrides );
            return new UpdateResult( blueprint.projectId(), effective );
        } );
        eventPublisher.publish( DashboardEvent.of(
                "team.updated",
                result.projectId(),
                blueprintId,
                null,
                "Updated blueprint team override (overrideApplied=" + result.effectiveTeam().blueprintOverrideApplied() + ")",
                now ) );
        return result.effectiveTeam();
    }

    /**
     * Clears any per-blueprint model overrides so the blueprint inherits all roles from its owning project.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return the effective {@link TeamConfig} inherited from the project
     */
    public TeamConfig clearBlueprintTeamOverride( final BlueprintId blueprintId )
    {
        return setBlueprintTeamOverride( blueprintId, null, List.of(), List.of() );
    }

    /**
     * Resolves the effective team for a loaded blueprint without performing a redundant blueprint lookup.
     *
     * @param blueprint loaded blueprint; must not be {@code null}
     * @return immutable effective {@link TeamConfig}
     */
    TeamConfig resolveForBlueprint( final Blueprint blueprint )
    {
        final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                TeamScopeType.PROJECT, blueprint.projectId().value() );
        final List<TeamAssignment> blueprintOverrides = teamAssignmentStore.findByScope(
                TeamScopeType.BLUEPRINT, blueprint.id().value() );
        return TeamConfigPolicy.resolveEffective( projectAssignments, blueprintOverrides );
    }

    static List<TeamAssignment> toAssignments(
            final TeamScopeType scopeType,
            final UUID scopeId,
            final TeamConfig teamConfig,
            final Instant now )
    {
        final List<TeamAssignment> assignments = new ArrayList<>();
        assignments.add( new TeamAssignment(
                UUID.randomUUID(),
                scopeType,
                scopeId,
                AgentRole.ORCHESTRATOR,
                teamConfig.orchestratorModelId(),
                now ) );
        for( final String coderId : teamConfig.coderModelIds() )
        {
            assignments.add( new TeamAssignment(
                    UUID.randomUUID(),
                    scopeType,
                    scopeId,
                    AgentRole.CODER,
                    coderId,
                    now ) );
        }
        for( final String reviewerId : teamConfig.reviewerModelIds() )
        {
            assignments.add( new TeamAssignment(
                    UUID.randomUUID(),
                    scopeType,
                    scopeId,
                    AgentRole.REVIEWER,
                    reviewerId,
                    now ) );
        }
        return List.copyOf( assignments );
    }

    static List<TeamAssignment> buildOverrideAssignments(
            final BlueprintId blueprintId,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides,
            final Instant now )
    {
        final List<TeamAssignment> overrides = new ArrayList<>();
        if( orchestratorOverride != null && !orchestratorOverride.isBlank() )
        {
            overrides.add( new TeamAssignment(
                    UUID.randomUUID(),
                    TeamScopeType.BLUEPRINT,
                    blueprintId.value(),
                    AgentRole.ORCHESTRATOR,
                    orchestratorOverride.trim(),
                    now ) );
        }
        if( coderOverrides != null )
        {
            coderOverrides.stream()
                    .filter( Objects::nonNull )
                    .map( String::trim )
                    .filter( s -> !s.isEmpty() )
                    .distinct()
                    .forEach( modelId -> overrides.add( new TeamAssignment(
                            UUID.randomUUID(),
                            TeamScopeType.BLUEPRINT,
                            blueprintId.value(),
                            AgentRole.CODER,
                            modelId,
                            now ) ) );
        }
        if( reviewerOverrides != null )
        {
            reviewerOverrides.stream()
                    .filter( Objects::nonNull )
                    .map( String::trim )
                    .filter( s -> !s.isEmpty() )
                    .distinct()
                    .forEach( modelId -> overrides.add( new TeamAssignment(
                            UUID.randomUUID(),
                            TeamScopeType.BLUEPRINT,
                            blueprintId.value(),
                            AgentRole.REVIEWER,
                            modelId,
                            now ) ) );
        }
        return List.copyOf( overrides );
    }
}
