package se.acme.aidashboard.ui;

import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.service.DashboardEventPublisher;
import io.smallrye.mutiny.Multi;
import jakarta.inject.Inject;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.jboss.resteasy.reactive.RestStreamElementType;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Streams live {@link DashboardEvent} updates to connected browsers over Server-Sent Events.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@OperatorEndpoint
@Path( "/ui/api/events" )
public final class UiEventStreamResource
{
    private final DashboardEventPublisher eventPublisher;

    /**
     * Creates a new {@link UiEventStreamResource}.
     *
     * @param eventPublisher live event bus; must not be {@code null}
     */
    @Inject
    public UiEventStreamResource( final DashboardEventPublisher eventPublisher )
    {
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
    }

    /**
     * Opens a Server-Sent Events stream emitting an immediate connection event, periodic keepalive heartbeats, and all
     * committed dashboard domain events.
     *
     * @return reactive stream of {@link DashboardEvent}
     */
    @GET
    @Produces( MediaType.SERVER_SENT_EVENTS )
    @RestStreamElementType( MediaType.APPLICATION_JSON )
    public Multi<DashboardEvent> streamEvents()
    {
        final Multi<DashboardEvent> connected = Multi.createFrom().item(
                DashboardEvent.of( "stream.connected", null, null, null, "Connected to live dashboard stream", Instant.now() ) );
        final Multi<DashboardEvent> heartbeat = Multi.createFrom().ticks().every( Duration.ofSeconds( 25 ) )
                .map( tick -> DashboardEvent.of( "stream.heartbeat", null, null, null, "", Instant.now() ) );
        return Multi.createBy().merging().streams( connected, eventPublisher.stream(), heartbeat );
    }
}
