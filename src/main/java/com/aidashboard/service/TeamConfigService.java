package com.aidashboard.service;

import com.aidashboard.core.TeamConfigPolicy;
import com.aidashboard.domain.AgentRole;
import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.ModelDefinition;
import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.domain.TeamAssignment;
import com.aidashboard.domain.TeamConfig;
import com.aidashboard.domain.TeamScopeType;
import com.aidashboard.persistence.ModelCatalogStore;
import com.aidashboard.persistence.PlanStore;
import com.aidashboard.persistence.ProjectStore;
import com.aidashboard.persistence.TeamAssignmentStore;
import com.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Manages project-level team configurations and optional per-plan model overrides.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class TeamConfigService
{
    private final ProjectStore projectStore;
    private final PlanStore planStore;
    private final ModelCatalogStore modelCatalogStore;
    private final TeamAssignmentStore teamAssignmentStore;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * Creates a new {@link TeamConfigService}.
     *
     * @param projectStore project persistence store; must not be {@code null}
     * @param planStore plan persistence store; must not be {@code null}
     * @param modelCatalogStore model catalog store; must not be {@code null}
     * @param teamAssignmentStore team assignment store; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     */
    @Inject
    public TeamConfigService(
            final ProjectStore projectStore,
            final PlanStore planStore,
            final ModelCatalogStore modelCatalogStore,
            final TeamAssignmentStore teamAssignmentStore,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock )
    {
        this.projectStore = Objects.requireNonNull( projectStore, "projectStore must not be null" );
        this.planStore = Objects.requireNonNull( planStore, "planStore must not be null" );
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
    public TeamConfig getProjectTeam( final String projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        projectStore.findById( projectId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Project", projectId ) );
        final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope( TeamScopeType.PROJECT, projectId );
        return TeamConfigPolicy.resolveEffective( projectAssignments, List.of() );
    }

    /**
     * Resolves the effective team configuration for an overview plan, applying any plan-level overrides.
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @return immutable effective {@link TeamConfig}
     * @throws ResourceNotFoundException if the plan does not exist
     */
    public TeamConfig getEffectivePlanTeam( final String planId )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final OverviewPlan plan = planStore.findById( planId )
                .orElseThrow( () -> ResourceNotFoundException.of( "Plan", planId ) );
        return resolveForPlan( plan );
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
            final String projectId,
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
                    projectId,
                    toAssignments( TeamScopeType.PROJECT, projectId, desired, now ) );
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
     * Sets optional per-plan overrides for one or more roles; any {@code null} or empty role inherits project defaults.
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @param orchestratorOverride optional orchestrator model override
     * @param coderOverrides optional coder model overrides
     * @param reviewerOverrides optional reviewer model overrides
     * @return the resolved effective {@link TeamConfig} for the plan
     */
    public TeamConfig setPlanTeamOverride(
            final String planId,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final Instant now = clock.instant();
        final record UpdateResult( String projectId, TeamConfig effectiveTeam )
        {
        }
        final UpdateResult result = transactionBoundary.inTransaction( () ->
        {
            final OverviewPlan plan = planStore.findById( planId )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Plan", planId ) );
            final List<TeamAssignment> overrides = buildOverrideAssignments(
                    plan.id(), orchestratorOverride, coderOverrides, reviewerOverrides, now );
            final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                    TeamScopeType.PROJECT, plan.projectId() );
            final TeamConfig effective = TeamConfigPolicy.resolveEffective( projectAssignments, overrides );
            final List<ModelDefinition> catalog = modelCatalogStore.findAll( true );
            TeamConfigPolicy.validateAgainstCatalog( effective, catalog );
            teamAssignmentStore.replaceForScope( TeamScopeType.PLAN, plan.id(), overrides );
            return new UpdateResult( plan.projectId(), effective );
        } );
        eventPublisher.publish( DashboardEvent.of(
                "team.updated",
                result.projectId(),
                planId,
                null,
                "Updated plan team override (overrideApplied=" + result.effectiveTeam().planOverrideApplied() + ")",
                now ) );
        return result.effectiveTeam();
    }

    /**
     * Clears any per-plan model overrides so the plan inherits all roles from its owning project.
     *
     * @param planId overview plan identifier; must not be {@code null}
     * @return the effective {@link TeamConfig} inherited from the project
     */
    public TeamConfig clearPlanTeamOverride( final String planId )
    {
        return setPlanTeamOverride( planId, null, List.of(), List.of() );
    }

    /**
     * Resolves the effective team for a loaded plan without performing a redundant plan lookup.
     *
     * @param plan loaded overview plan; must not be {@code null}
     * @return immutable effective {@link TeamConfig}
     */
    TeamConfig resolveForPlan( final OverviewPlan plan )
    {
        final List<TeamAssignment> projectAssignments = teamAssignmentStore.findByScope(
                TeamScopeType.PROJECT, plan.projectId() );
        final List<TeamAssignment> planOverrides = teamAssignmentStore.findByScope(
                TeamScopeType.PLAN, plan.id() );
        return TeamConfigPolicy.resolveEffective( projectAssignments, planOverrides );
    }

    static List<TeamAssignment> toAssignments(
            final TeamScopeType scopeType,
            final String scopeId,
            final TeamConfig teamConfig,
            final Instant now )
    {
        final List<TeamAssignment> assignments = new ArrayList<>();
        assignments.add( new TeamAssignment(
                UUID.randomUUID().toString(),
                scopeType,
                scopeId,
                AgentRole.ORCHESTRATOR,
                teamConfig.orchestratorModelId(),
                now ) );
        for( final String coderId : teamConfig.coderModelIds() )
        {
            assignments.add( new TeamAssignment(
                    UUID.randomUUID().toString(),
                    scopeType,
                    scopeId,
                    AgentRole.CODER,
                    coderId,
                    now ) );
        }
        for( final String reviewerId : teamConfig.reviewerModelIds() )
        {
            assignments.add( new TeamAssignment(
                    UUID.randomUUID().toString(),
                    scopeType,
                    scopeId,
                    AgentRole.REVIEWER,
                    reviewerId,
                    now ) );
        }
        return List.copyOf( assignments );
    }

    static List<TeamAssignment> buildOverrideAssignments(
            final String planId,
            final String orchestratorOverride,
            final List<String> coderOverrides,
            final List<String> reviewerOverrides,
            final Instant now )
    {
        final List<TeamAssignment> overrides = new ArrayList<>();
        if( orchestratorOverride != null && !orchestratorOverride.isBlank() )
        {
            overrides.add( new TeamAssignment(
                    UUID.randomUUID().toString(),
                    TeamScopeType.PLAN,
                    planId,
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
                            UUID.randomUUID().toString(),
                            TeamScopeType.PLAN,
                            planId,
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
                            UUID.randomUUID().toString(),
                            TeamScopeType.PLAN,
                            planId,
                            AgentRole.REVIEWER,
                            modelId,
                            now ) ) );
        }
        return List.copyOf( overrides );
    }
}
