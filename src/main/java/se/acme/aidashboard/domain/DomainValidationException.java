package se.acme.aidashboard.domain;

/**
 * Indicates that an input or domain invariant failed validation.
 *
 * <p>Thread safety: Immutable after construction.</p>
 */
public final class DomainValidationException extends RuntimeException
{
    private static final long serialVersionUID = 1L;

    /**
     * Creates a validation exception with a descriptive message.
     *
     * @param message explanation of the violated invariant
     */
    public DomainValidationException( final String message )
    {
        super( message );
    }
}
