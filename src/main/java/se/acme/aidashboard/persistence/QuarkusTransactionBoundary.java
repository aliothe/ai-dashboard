package se.acme.aidashboard.persistence;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * Quarkus JTA-backed {@link TransactionBoundary} composing a fair JVM write lock outside {@link JtaTransactionExecutor}
 * so concurrent write transactions serialize cleanly across the entire Narayana commit lifecycle.
 *
 * <p>Thread safety: Thread-safe; serializes write transactions in FIFO order while keeping WAL reads concurrent.</p>
 */
@Singleton
public final class QuarkusTransactionBoundary implements TransactionBoundary
{
    private final ReentrantLock writeLock = new ReentrantLock( true );
    private final JtaTransactionExecutor jtaExecutor;

    /**
     * Creates a new {@link QuarkusTransactionBoundary}.
     *
     * @param jtaExecutor JTA transaction executor; must not be {@code null}
     */
    @Inject
    public QuarkusTransactionBoundary( final JtaTransactionExecutor jtaExecutor )
    {
        this.jtaExecutor = Objects.requireNonNull( jtaExecutor, "jtaExecutor must not be null" );
    }

    @Override
    public <T> T inTransaction( final Supplier<T> action )
    {
        Objects.requireNonNull( action, "action must not be null" );
        writeLock.lock();
        try
        {
            return jtaExecutor.execute( action );
        }
        finally
        {
            writeLock.unlock();
        }
    }
}
