package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Represents the resolved effective model roster for a project or blueprint.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable lists.</p>
 *
 * @param orchestratorModelId single model selected as orchestrator
 * @param coderModelIds one or more models authorized to claim and implement tasks
 * @param reviewerModelIds one or more models authorized to review and approve tasks
 * @param blueprintOverrideApplied {@code true} if any role on this config overrides project defaults at the blueprint level
 */
public record TeamConfig(
        String orchestratorModelId,
        List<String> coderModelIds,
        List<String> reviewerModelIds,
        boolean blueprintOverrideApplied )
{
    public TeamConfig
    {
        if( orchestratorModelId == null || orchestratorModelId.isBlank() )
        {
            throw new DomainValidationException( "Exactly one orchestrator model must be selected" );
        }
        Objects.requireNonNull( coderModelIds, "coderModelIds must not be null" );
        Objects.requireNonNull( reviewerModelIds, "reviewerModelIds must not be null" );
        coderModelIds = coderModelIds.stream()
                .filter( Objects::nonNull )
                .map( String::trim )
                .filter( s -> !s.isEmpty() )
                .distinct()
                .toList();
        reviewerModelIds = reviewerModelIds.stream()
                .filter( Objects::nonNull )
                .map( String::trim )
                .filter( s -> !s.isEmpty() )
                .distinct()
                .toList();
        if( coderModelIds.isEmpty() )
        {
            throw new DomainValidationException( "At least one coder model must be selected" );
        }
        if( reviewerModelIds.isEmpty() )
        {
            throw new DomainValidationException( "At least one reviewer model must be selected" );
        }
        orchestratorModelId = orchestratorModelId.trim();
    }

    /**
     * Returns an unmodifiable list of model IDs authorized for {@code role}.
     *
     * @param role the role to query; must not be {@code null}
     * @return unmodifiable list of authorized model IDs
     */
    public List<String> allowedModelsFor( final AgentRole role )
    {
        Objects.requireNonNull( role, "role must not be null" );
        return switch( role )
        {
            case ORCHESTRATOR -> List.of( orchestratorModelId );
            case CODER -> coderModelIds;
            case REVIEWER -> reviewerModelIds;
        };
    }

    /**
     * Checks whether {@code modelId} is authorized to act in {@code role}.
     *
     * @param role the required role; must not be {@code null}
     * @param modelId the model identifier presented by the agent
     * @return {@code true} if {@code modelId} belongs to {@link #allowedModelsFor(AgentRole)}
     */
    public boolean isAuthorized( final AgentRole role, final String modelId )
    {
        if( modelId == null || modelId.isBlank() )
        {
            return false;
        }
        return allowedModelsFor( role ).contains( modelId.trim() );
    }
}
