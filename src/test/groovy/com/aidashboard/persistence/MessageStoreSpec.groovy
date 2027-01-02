package com.aidashboard.persistence

import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.domain.Message
import se.acme.aidashboard.persistence.JdbcMessageStore
import se.acme.aidashboard.persistence.PersistenceException
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MessageStoreSpec extends Specification
{
    private static final Instant CREATED = Instant.parse( "2027-01-01T10:00:00Z" )
    private static final Message.Actor OPERATOR = Message.Actor.operator()
    private static final Message.Actor CODEX = Message.Actor.local( "codex", "first-session" )
    private static final Message.Actor ANTIGRAVITY = Message.Actor.local( "antigravity", null )
    private static final Message.Actor VERIFIED_ANTIGRAVITY = Message.Actor.authenticated( "antigravity", null )

    @TempDir
    Path tempDir

    def "migration preserves existing catalog and acknowledgement receipts survive restart"()
    {
        given:
        final def prior = new SqliteTestHarness( tempDir, "7" )
        prior.modelCatalogService.registerModel( "legacy-id", "Legacy model", "Local" )
        final def upgraded = new SqliteTestHarness( tempDir )
        def store = new JdbcMessageStore( upgraded.dataSource )
        final Message batch = store.insert( draft( "broadcast", OPERATOR, "*", null ), "batch" )
        final Message directed = store.insert(
                draft( "directed", CODEX, ANTIGRAVITY.address(), ANTIGRAVITY.provenance() ), "directed" )
        assert store.acknowledge( batch.id(), ANTIGRAVITY, CREATED )
        assert store.acknowledge( batch.id(), VERIFIED_ANTIGRAVITY, CREATED )

        when:
        final def restarted = new JdbcMessageStore( new SqliteTestHarness( tempDir ).dataSource )
        final def firstPage = restarted.list( ANTIGRAVITY, "inbox", 0L, 1 )
        final def nextPage = restarted.list( ANTIGRAVITY, "inbox", firstPage[ 0 ].sequence(), 1 )

        then:
        upgraded.modelCatalogService.listModels( true )*.id().contains( "legacy-id" )
        batch.sequence() < directed.sequence()
        firstPage*.id() == [ batch.id() ]
        nextPage*.id() == [ directed.id() ]
        firstPage[ 0 ].acknowledgedBy() == [ "antigravity" ]
        restarted.findById( batch.id(), OPERATOR ).orElseThrow().acknowledgedBy() ==
                [ "AUTHENTICATED:antigravity", "LOCAL_UNVERIFIED:antigravity" ]
        restarted.list( VERIFIED_ANTIGRAVITY, "inbox", 0L, 100 )*.id() == [ batch.id() ]
        restarted.list( CODEX, "sent", 0L, 100 )*.id() == [ directed.id() ]
        !restarted.acknowledge( batch.id(), ANTIGRAVITY, CREATED.plusSeconds( 30 ) )
    }

    def "idempotency keys belong to a durable mailbox and provenance"()
    {
        given:
        def store = new JdbcMessageStore( new SqliteTestHarness( tempDir ).dataSource )
        final def first = store.insert(
                draft( "first", CODEX, ANTIGRAVITY.address(), ANTIGRAVITY.provenance() ), "retry" )
        final Message.Actor reconnect = Message.Actor.local( "codex", "second-session" )
        final Message.Actor verified = Message.Actor.authenticated( "codex", null )

        when:
        store.insert( draft( "duplicate", reconnect, ANTIGRAVITY.address(), ANTIGRAVITY.provenance() ), "retry" )

        then:
        thrown( PersistenceException )
        store.findByRequest( reconnect, "retry" ).orElseThrow() == first
        store.findByRequest( verified, "retry" ).isEmpty()
        store.list( CODEX, "sent", 0L, 100 ) == [ first ]
    }

    def "competing acknowledgements produce a single receipt per mailbox"()
    {
        given:
        def store = new JdbcMessageStore( new SqliteTestHarness( tempDir ).dataSource )
        Message broadcast = store.insert( draft( "broadcast", OPERATOR, "*", null ), "request" )
        def executor = Executors.newFixedThreadPool( 4 )

        when:
        def attempts = ( 1..8 ).collect {
            def actor = Message.Actor.local( "codex", "session-" + it )
            executor.submit( { store.acknowledge( broadcast.id(), actor, CREATED ) } as Callable<Boolean> )
        }
        def results = attempts.collect { it.get( 10, TimeUnit.SECONDS ) }

        then:
        results.count( true ) == 1
        store.findById( broadcast.id(), OPERATOR ).orElseThrow().acknowledgedBy() == [ "LOCAL_UNVERIFIED:codex" ]

        cleanup:
        executor?.shutdownNow()
    }

    private static Message draft(
            final String id, final Message.Actor sender, final String recipient, final String recipientProvenance )
    {
        return new Message( 0L, id, id, null, sender, recipient, recipientProvenance, "Subject", "Body",
                null, null, null, CREATED, [] )
    }
}
