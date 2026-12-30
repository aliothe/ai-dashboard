package se.acme.aidashboard.core;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlueprintTeamConfig;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamConfig;
import se.acme.aidashboard.domain.UnauthorizedModelRoleException;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Resolves, validates, and authorizes project-level and blueprint-level model teams.
 *
 * <p>Thread safety: Stateless utility class; all methods are pure and thread-safe.</p>
 */
public final class TeamConfigPolicy
{
    private TeamConfigPolicy()
    {
    }

    /**
     * Resolves an effective {@link TeamConfig} by layering optional blueprint-level role overrides over project
     * defaults.
     *
     * <p>If a role has one or more blueprint-scoped assignments, those assignments replace the project assignments for
     * that role; otherwise the project assignments apply.</p>
     *
     * @param projectAssignments project-level team assignments; must not be {@code null}
     * @param blueprintOverrides blueprint-level override assignments (may be empty); must not be {@code null}
     * @return immutable resolved {@link TeamConfig}
     * @throws DomainValidationException if any required role is missing or more than one orchestrator is configured
     */
    public static TeamConfig resolveEffective(
            final List<TeamAssignment> projectAssignments,
            final List<TeamAssignment> blueprintOverrides )
    {
        Objects.requireNonNull( projectAssignments, "projectAssignments must not be null" );
        Objects.requireNonNull( blueprintOverrides, "blueprintOverrides must not be null" );

        final List<String> blueprintOrchestrators = modelsForRole( blueprintOverrides, AgentRole.ORCHESTRATOR );
        final List<String> blueprintCoders = modelsForRole( blueprintOverrides, AgentRole.CODER );
        final List<String> blueprintReviewers = modelsForRole( blueprintOverrides, AgentRole.REVIEWER );

        final List<String> effectiveOrchestrators = blueprintOrchestrators.isEmpty()
                ? modelsForRole( projectAssignments, AgentRole.ORCHESTRATOR )
                : blueprintOrchestrators;
        final List<String> effectiveCoders = blueprintCoders.isEmpty()
                ? modelsForRole( projectAssignments, AgentRole.CODER )
                : blueprintCoders;
        final List<String> effectiveReviewers = blueprintReviewers.isEmpty()
                ? modelsForRole( projectAssignments, AgentRole.REVIEWER )
                : blueprintReviewers;

        if( effectiveOrchestrators.size() != 1 )
        {
            throw new DomainValidationException(
                    "Team configuration requires exactly one ORCHESTRATOR model, found: "
                            + effectiveOrchestrators.size() );
        }

        final boolean overrideApplied = !blueprintOrchestrators.isEmpty()
                || !blueprintCoders.isEmpty()
                || !blueprintReviewers.isEmpty();

        return new TeamConfig(
                effectiveOrchestrators.getFirst(),
                effectiveCoders,
                effectiveReviewers,
                overrideApplied );
    }

    /**
     * Builds a {@link BlueprintTeamConfig} exposing the resolved effective team, project default team, and explicit
     * blueprint-level overrides per role.
     *
     * @param projectAssignments project-level team assignments; must not be {@code null}
     * @param blueprintOverrides blueprint-level override assignments (may be empty); must not be {@code null}
     * @return immutable {@link BlueprintTeamConfig}
     * @throws DomainValidationException if project defaults or effective team are invalid
     */
    public static BlueprintTeamConfig buildBlueprintTeamConfig(
            final List<TeamAssignment> projectAssignments,
            final List<TeamAssignment> blueprintOverrides )
    {
        Objects.requireNonNull( projectAssignments, "projectAssignments must not be null" );
        Objects.requireNonNull( blueprintOverrides, "blueprintOverrides must not be null" );

        final TeamConfig projectTeam = resolveEffective( projectAssignments, List.of() );
        final TeamConfig effectiveTeam = resolveEffective( projectAssignments, blueprintOverrides );
        final List<String> orchestratorOverrides = modelsForRole( blueprintOverrides, AgentRole.ORCHESTRATOR );
        final String orchestratorOverride = orchestratorOverrides.isEmpty() ? null : orchestratorOverrides.getFirst();
        final List<String> coderOverrides = modelsForRole( blueprintOverrides, AgentRole.CODER );
        final List<String> reviewerOverrides = modelsForRole( blueprintOverrides, AgentRole.REVIEWER );

        return new BlueprintTeamConfig(
                effectiveTeam,
                projectTeam,
                orchestratorOverride,
                coderOverrides,
                reviewerOverrides );
    }

    /**
     * Validates that every model referenced by {@code config} exists in {@code catalog} and is enabled.
     *
     * @param config the team configuration to validate; must not be {@code null}
     * @param catalog all known models in the catalog; must not be {@code null}
     * @throws DomainValidationException if any referenced model is missing or disabled
     */
    public static void validateAgainstCatalog(
            final TeamConfig config,
            final Collection<ModelDefinition> catalog )
    {
        Objects.requireNonNull( config, "config must not be null" );
        Objects.requireNonNull( catalog, "catalog must not be null" );

        final Map<String, ModelDefinition> byId = catalog.stream()
                .collect( Collectors.toMap( ModelDefinition::id, Function.identity(), ( left, right ) -> left ) );

        assertModelEnabled( config.orchestratorModelId(), AgentRole.ORCHESTRATOR, byId );
        for( final String coderId : config.coderModelIds() )
        {
            assertModelEnabled( coderId, AgentRole.CODER, byId );
        }
        for( final String reviewerId : config.reviewerModelIds() )
        {
            assertModelEnabled( reviewerId, AgentRole.REVIEWER, byId );
        }
    }

    /**
     * Verifies that {@code modelId} is authorized to perform {@code role} under {@code teamConfig}.
     *
     * @param teamConfig effective team configuration; must not be {@code null}
     * @param role required functional role; must not be {@code null}
     * @param modelId model identifier presented by the agent
     * @throws UnauthorizedModelRoleException if {@code modelId} is not configured for {@code role}
     */
    public static void assertAuthorized(
            final TeamConfig teamConfig,
            final AgentRole role,
            final String modelId )
    {
        Objects.requireNonNull( teamConfig, "teamConfig must not be null" );
        Objects.requireNonNull( role, "role must not be null" );
        if( !teamConfig.isAuthorized( role, modelId ) )
        {
            throw new UnauthorizedModelRoleException( role, modelId, teamConfig.allowedModelsFor( role ) );
        }
    }

    private static List<String> modelsForRole( final List<TeamAssignment> assignments, final AgentRole role )
    {
        return assignments.stream()
                .filter( a -> a.role() == role )
                .map( TeamAssignment::modelId )
                .distinct()
                .toList();
    }

    private static void assertModelEnabled(
            final String modelId,
            final AgentRole role,
            final Map<String, ModelDefinition> catalogById )
    {
        final ModelDefinition definition = catalogById.get( modelId );
        if( definition == null )
        {
            throw new DomainValidationException(
                    "Unknown model '" + modelId + "' assigned to role " + role + ". Register it in the model catalog first." );
        }
        if( !definition.enabled() )
        {
            throw new DomainValidationException(
                    "Model '" + modelId + "' assigned to role " + role + " is currently disabled." );
        }
    }
}
