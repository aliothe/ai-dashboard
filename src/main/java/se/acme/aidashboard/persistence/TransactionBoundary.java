package se.acme.aidashboard.persistence;

import java.util.function.Supplier;

/**
 * Executes a unit of persistence work within a single atomic transaction boundary.
 *
 * <p>Implementations must commit the transaction if {@code action} completes normally and roll back
 * if {@code action} throws a runtime exception.</p>
 */
@FunctionalInterface
public interface TransactionBoundary
{
    /**
     * Runs {@code action} inside an atomic write transaction and returns its result.
     *
     * @param action the transactional work to execute; must not be {@code null}
     * @param <T> the result type
     * @return the value returned by {@code action}
     */
    <T> T inTransaction( Supplier<T> action );
}
