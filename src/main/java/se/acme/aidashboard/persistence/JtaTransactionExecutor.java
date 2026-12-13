package se.acme.aidashboard.persistence;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.transaction.Transactional;

import java.util.Objects;
import java.util.function.Supplier;

/**
 * Runs a supplied unit of work inside a Jakarta JTA transaction managed by Narayana.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@ApplicationScoped
public class JtaTransactionExecutor
{
    /**
     * Executes {@code action} within a JTA transaction, committing on normal completion and rolling back on failure.
     *
     * @param action transactional work to run; must not be {@code null}
     * @param <T> result type
     * @return value returned by {@code action}
     */
    @Transactional
    public <T> T execute( final Supplier<T> action )
    {
        Objects.requireNonNull( action, "action must not be null" );
        return action.get();
    }
}
