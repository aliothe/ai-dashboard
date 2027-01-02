package se.acme.aidashboard.service

import se.acme.aidashboard.domain.Message.Actor
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class AgentPresenceSpec extends Specification
{
    def "reported sessions become stale or explicitly disconnect before expiration"()
    {
        given:
        final TestClock clock = new TestClock()
        final AgentPresence presence = new AgentPresence( clock )
        final Actor first = Actor.local( "codex", "one" )
        final Actor second = Actor.local( "codex", "two" )

        when:
        presence.heartbeat( first, false )
        presence.heartbeat( second, true )

        then:
        presence.list( first )*.status() == [ AgentPresence.Status.RECENT, AgentPresence.Status.DISCONNECTED ]

        when:
        clock.now = clock.now.plusSeconds( 120 )

        then:
        presence.list( first )*.status() == [ AgentPresence.Status.STALE, AgentPresence.Status.DISCONNECTED ]

        when:
        clock.now = clock.now.plusSeconds( 3480 )

        then:
        presence.list( first ).empty
    }

    def "concurrent sessions stay distinct and readers see only matching provenance"()
    {
        given:
        final AgentPresence presence = new AgentPresence( new TestClock() )
        final Actor local = Actor.local( "codex", "one" )
        final Actor bearer = Actor.authenticated( "codex", "one" )
        final List<Callable<AgentPresence.Activity>> reports = ( 1..16 ).collect { final int index ->
            { presence.heartbeat( Actor.local( "codex", "worker-" + index ), false ) } as Callable<AgentPresence.Activity>
        }

        when:
        try( def executor = Executors.newFixedThreadPool( 4 ) )
        {
            executor.invokeAll( reports ).each { it.get() }
        }
        presence.heartbeat( local, false )
        presence.heartbeat( bearer, true )

        then:
        presence.list( local ).size() == 17
        presence.list( bearer )*.status() == [ AgentPresence.Status.DISCONNECTED ]
        presence.list( Actor.operator() ).size() == 18
    }

    private static final class TestClock extends Clock
    {
        Instant now = Instant.parse( "2027-01-01T00:00:00Z" )

        @Override
        Instant instant()
        {
            return now
        }

        @Override
        ZoneId getZone()
        {
            return ZoneOffset.UTC
        }

        @Override
        Clock withZone( final ZoneId zone )
        {
            return Clock.fixed( now, zone )
        }
    }
}
