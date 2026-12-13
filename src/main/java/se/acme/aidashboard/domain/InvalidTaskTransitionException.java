package se.acme.aidashboard.domain;

/**
 * Indicates an illegal lifecycle transition for a task.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class InvalidTaskTransitionException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    /**
     * Creates a transition exception with a descriptive explanation.
     *
     * @param message explanation of why the transition is not permitted
     */
    public InvalidTaskTransitionException( final String message )
    {
        super( message );
    }
}
