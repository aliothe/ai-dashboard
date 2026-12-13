package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.DashboardEvent;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.subscription.MultiEmitter;
import jakarta.inject.Singleton;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe in-process pub/sub bus broadcasting committed {@link DashboardEvent} instances to SSE subscribers.
 *
 * <p>Thread safety: Thread-safe; backed by a concurrent subscriber set.</p>
 */
@Singleton
public final class DashboardEventBus implements DashboardEventPublisher
{
    private final Set<MultiEmitter<? super DashboardEvent>> subscribers = ConcurrentHashMap.newKeySet();

    @Override
    public void publish( final DashboardEvent event )
    {
        Objects.requireNonNull( event, "event must not be null" );
        for( final MultiEmitter<? super DashboardEvent> emitter : subscribers )
        {
            if( emitter.isCancelled() )
            {
                subscribers.remove( emitter );
            }
            else
            {
                emitter.emit( event );
            }
        }
    }

    @Override
    public Multi<DashboardEvent> stream()
    {
        return Multi.createFrom().emitter( emitter ->
        {
            subscribers.add( emitter );
            emitter.onTermination( () -> subscribers.remove( emitter ) );
        } );
    }

    @Override
    public int activeSubscriberCount()
    {
        subscribers.removeIf( MultiEmitter::isCancelled );
        return subscribers.size();
    }
}
