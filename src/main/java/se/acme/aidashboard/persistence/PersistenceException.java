package se.acme.aidashboard.persistence;

/**
 * Indicates an unrecoverable database persistence failure.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class PersistenceException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    /**
     * Creates a new persistence exception with a message and underlying cause.
     *
     * @param message descriptive error message
     * @param cause underlying database exception
     */
    public PersistenceException( final String message, final Throwable cause )
    {
        super( message, cause );
    }
}
