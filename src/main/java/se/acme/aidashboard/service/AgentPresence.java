package se.acme.aidashboard.service;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Message.Actor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Tracks recent client reports independently of durable mailboxes.
 *
 * <p>Thread safety. Synchronized operations protect the bounded registry.</p>
 */
@Singleton
public final class AgentPresence
{
    private static final Duration RECENT_FOR = Duration.ofMinutes( 2 );
    private static final Duration RETAIN_FOR = Duration.ofHours( 1 );
    private static final int CAPACITY = 1024;
    private static final String DEFAULT_LABEL = "default";
    private final Map<Key, Activity> entries = new HashMap<>();
    private final Clock clock;

    @Inject
    AgentPresence( final Clock clock )
    {
        this.clock = clock;
    }

    /**
     * Records activity or an explicit disconnect from the reporting instance.
     *
     * @param actor reporting agent
     * @param disconnected whether the session reports a disconnect
     * @return the stored report
     * @throws DomainValidationException if the actor is the operator or the registry is full
     */
    public synchronized Activity heartbeat( final Actor actor, final boolean disconnected )
    {
        if( Actor.OPERATOR.equals( actor.provenance() ) )
        {
            throw new DomainValidationException( "Only agents can report activity" );
        }
        final Instant now = clock.instant();
        expire( now );
        final String label = actor.sessionId() == null ? DEFAULT_LABEL : actor.sessionId();
        final Key key = new Key( actor.provenance(), actor.address(), label );
        if( entries.size() >= CAPACITY && !entries.containsKey( key ) )
        {
            throw new DomainValidationException( "Agent activity registry is full" );
        }
        final Activity report = new Activity( key.address(), key.sessionLabel(), key.provenance(), now,
                disconnected ? Status.DISCONNECTED : Status.RECENT );
        entries.put( key, report );
        return report;
    }

    /**
     * Lists recent, stale, and explicitly disconnected reports visible to the reader.
     *
     * @param reader operator or agent
     * @return immutable activity snapshot
     */
    public synchronized List<Activity> list( final Actor reader )
    {
        final Instant now = clock.instant();
        expire( now );
        return entries.values().stream()
                .filter( entry -> Actor.OPERATOR.equals( reader.provenance() )
                        || reader.provenance().equals( entry.provenance() ) )
                .map( entry -> entry.status() == Status.RECENT && !entry.lastSeen().plus( RECENT_FOR ).isAfter( now )
                        ? new Activity( entry.address(), entry.sessionLabel(), entry.provenance(),
                                entry.lastSeen(), Status.STALE )
                        : entry )
                .sorted( Comparator.comparing( Activity::address ).thenComparing( Activity::sessionLabel )
                        .thenComparing( Activity::provenance ) )
                .toList();
    }

    private void expire( final Instant now )
    {
        entries.values().removeIf( entry -> !entry.lastSeen().plus( RETAIN_FOR ).isAfter( now ) );
    }

    /** Reported activity state. */
    public enum Status
    {
        RECENT, STALE, DISCONNECTED
    }

    /**
     * Represents one client instance's last report.
     *
     * @param address durable mailbox address
     * @param sessionLabel nonsecret client instance label
     * @param provenance source of the reported identity
     * @param lastSeen dashboard timestamp of the last report
     * @param status reported activity state
     */
    public record Activity( String address, String sessionLabel, String provenance, Instant lastSeen, Status status )
    {
    }

    private record Key( String provenance, String address, String sessionLabel )
    {
    }
}
