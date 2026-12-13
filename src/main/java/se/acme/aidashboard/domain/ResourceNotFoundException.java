package se.acme.aidashboard.domain;

/**
 * Indicates that a requested entity (project, plan, task, or model) does not exist.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class ResourceNotFoundException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    /**
     * Creates a not-found exception for a specific entity type and identifier.
     *
     * @param resourceType entity kind (for example, {@code "Plan"})
     * @param id identifier that was not found
     * @return a new {@link ResourceNotFoundException}
     */
    public static ResourceNotFoundException of( final String resourceType, final Object id )
    {
        return new ResourceNotFoundException( resourceType + " not found: " + id );
    }

    /**
     * Creates a not-found exception with a custom message.
     *
     * @param message descriptive error message
     */
    public ResourceNotFoundException( final String message )
    {
        super( message );
    }
}
