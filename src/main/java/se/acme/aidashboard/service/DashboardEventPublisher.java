package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.DashboardEvent;
import io.smallrye.mutiny.Multi;

import java.util.List;

/**
 * Publishes committed domain changes to live dashboard subscribers.
 */
public interface DashboardEventPublisher
{
    /**
     * Publishes a single event to all active subscribers.
     *
     * @param event event to broadcast; must not be {@code null}
     */
    void publish( DashboardEvent event );

    /**
     * Publishes a batch of events in order after a transaction commits.
     *
     * @param events events to broadcast; must not be {@code null}
     */
    default void publishAll( final List<DashboardEvent> events )
    {
        for( final DashboardEvent event : events )
        {
            publish( event );
        }
    }

    /**
     * Returns a live stream of dashboard events for a browser SSE connection.
     *
     * @return reactive {@link Multi} emitting {@link DashboardEvent} instances
     */
    Multi<DashboardEvent> stream();

    /**
     * Returns the current number of active live browser SSE subscribers.
     *
     * @return non-negative count of connected SSE subscribers
     */
    default int activeSubscriberCount()
    {
        return 0;
    }
}
