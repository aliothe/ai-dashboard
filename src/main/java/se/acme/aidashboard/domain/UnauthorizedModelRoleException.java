package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Indicates that an agent attempted an action using a model not assigned to the required role in the active team.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class UnauthorizedModelRoleException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    private final AgentRole requiredRole;
    private final String requestedModelId;
    private final transient List<String> allowedModelIds;

    /**
     * Creates an authorization failure detailing the required role and allowed models.
     *
     * @param requiredRole the role required for the operation; must not be {@code null}
     * @param requestedModelId the model identifier presented by the caller
     * @param allowedModelIds the models configured for {@code requiredRole}; must not be {@code null}
     */
    public UnauthorizedModelRoleException(
            final AgentRole requiredRole,
            final String requestedModelId,
            final List<String> allowedModelIds )
    {
        super( buildMessage( requiredRole, requestedModelId, allowedModelIds ) );
        this.requiredRole = Objects.requireNonNull( requiredRole, "requiredRole must not be null" );
        this.requestedModelId = requestedModelId == null ? "" : requestedModelId;
        this.allowedModelIds = List.copyOf( Objects.requireNonNull( allowedModelIds, "allowedModelIds must not be null" ) );
    }

    private static String buildMessage(
            final AgentRole role,
            final String modelId,
            final List<String> allowed )
    {
        return "Model '" + modelId + "' is not authorized for role " + role
                + ". Allowed models for " + role + ": " + allowed;
    }

    /**
     * Returns the role required by the rejected operation.
     *
     * @return the required {@link AgentRole}
     */
    public AgentRole requiredRole()
    {
        return requiredRole;
    }

    /**
     * Returns the unauthorized model identifier provided by the caller.
     *
     * @return the requested model ID
     */
    public String requestedModelId()
    {
        return requestedModelId;
    }

    /**
     * Returns an unmodifiable list of models authorized for {@link #requiredRole()}.
     *
     * @return unmodifiable list of allowed model IDs
     */
    public List<String> allowedModelIds()
    {
        return allowedModelIds;
    }
}
