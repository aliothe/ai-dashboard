package se.acme.aidashboard.service

import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.DashboardEvent
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.Message
import se.acme.aidashboard.domain.Message.Actor
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.persistence.BlueprintStore
import se.acme.aidashboard.persistence.MessageStore
import se.acme.aidashboard.persistence.ProjectStore
import se.acme.aidashboard.persistence.TaskStore
import se.acme.aidashboard.persistence.TransactionBoundary
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.function.Supplier

class MessagePolicySpec extends Specification
{
    private final MessageStore messages = Mock()
    private final ProjectStore projects = Stub()
    private final BlueprintStore blueprints = Stub()
    private final TaskStore tasks = Stub()
    private final DashboardEventPublisher events = Mock()
    private final Instant now = Instant.parse( "2027-01-01T10:00:00Z" )
    private final MessageService service = createService( Optional.empty() )
    private final Actor codex = Actor.local( "codex", "one" )

    def "local and authenticated clients cannot claim reserved operator or broadcast addresses"()
    {
        when:
        factory.call( address )

        then:
        thrown( DomainValidationException )

        where:
        address    | factory
        "operator" | { String mailbox -> Actor.local( mailbox, null ) }
        "Operator" | { String mailbox -> Actor.authenticated( mailbox, null ) }
        "*"        | { String mailbox -> Actor.local( mailbox, null ) }
    }

    def "the other authentication mode cannot reply to a broadcast or acknowledge a private message"()
    {
        given:
        Actor authenticated = Actor.authenticated( "agy", null )
        Message broadcast = fixture( codex, "*", Actor.LOCAL_UNVERIFIED )
        Message directed = fixture( codex, "agy", Actor.LOCAL_UNVERIFIED )
        messages.findById( broadcast.id(), authenticated ) >> Optional.of( broadcast )
        messages.findById( directed.id(), authenticated ) >> Optional.of( directed )

        when:
        service.reply( authenticated, broadcast.id(), "Reply", "retry-1" )

        then:
        thrown( DomainValidationException )
        0 * messages.insert( _, _ )

        when:
        service.acknowledge( authenticated, directed.id() )

        then:
        thrown( DomainValidationException )
        0 * messages.acknowledge( _, _, _ )
        0 * events.publish( _ )
    }

    def "an agent cannot acknowledge its own broadcast after reconnecting"()
    {
        given:
        Actor reconnected = Actor.local( "codex", "two" )
        Message broadcast = fixture( codex, "*", Actor.LOCAL_UNVERIFIED )
        messages.findById( broadcast.id(), reconnected ) >> Optional.of( broadcast )

        when:
        service.acknowledge( reconnected, broadcast.id() )

        then:
        thrown( DomainValidationException )
        0 * messages.acknowledge( _, _, _ )
        0 * events.publish( _ )
    }

    def "private operator sends use the configured identity mode and emit a redacted notification"()
    {
        given:
        MessageService authenticated = createService( Optional.of( "[]" ) )

        when:
        authenticated.send( Actor.operator(), "agy", "Check", "Work details", "request", null, null, null )

        then:
        1 * messages.findByRequest( Actor.operator(), "request" ) >> Optional.empty()
        1 * messages.insert( { Message message ->
            message.recipient() == "agy" && message.recipientProvenance() == Actor.AUTHENTICATED
        }, "request" ) >> { Message message, String request -> message }
        1 * events.publish( { DashboardEvent event ->
            event.type() == "message.updated" && event.projectId() == null &&
                    !event.summary().contains( "Check" ) && !event.summary().contains( "Work details" )
        } )
    }

    def "a recipient can reply to a broadcast without exposing the reply to its other recipients"()
    {
        given:
        Message parent = fixture( codex, "*", Actor.LOCAL_UNVERIFIED )
        Actor agy = Actor.local( "agy", null )
        messages.findById( parent.id(), agy ) >> Optional.of( parent )

        when:
        service.reply( agy, parent.id(), "Received", "reply-1" )

        then:
        1 * messages.findByRequest( agy, "reply-1" ) >> Optional.empty()
        1 * messages.insert( { Message message ->
            message.parentId() == parent.id() && message.threadId() == parent.threadId() &&
                    message.recipient() == "codex" && message.recipientProvenance() == Actor.LOCAL_UNVERIFIED
        }, "reply-1" ) >> { Message message, String request -> message }
        1 * events.publish( _ )
    }

    def "inconsistent work references prevent a message and its notification"()
    {
        given:
        BlueprintId blueprintId = BlueprintId.random()
        ProjectId ownerId = ProjectId.random()
        Blueprint blueprint = new Blueprint(
                blueprintId, ownerId, "Fixture", "", BlueprintStatus.DRAFT, 3, false, now, now )
        blueprints.findById( blueprintId ) >> Optional.of( blueprint )

        when:
        service.send( codex, "agy", "Check", "Work details", "request",
                ProjectId.random().toString(), blueprintId.toString(), null )

        then:
        thrown( DomainValidationException )
        0 * messages.insert( _, _ )
        0 * events.publish( _ )
    }

    def "an identical retry with a different session does not emit another message"()
    {
        given:
        Message sent = fixture( codex, "agy", Actor.LOCAL_UNVERIFIED )
        Actor reconnected = Actor.local( "codex", "two" )
        messages.findByRequest( reconnected, "request" ) >> Optional.of( sent )

        when:
        Message retry = service.send( reconnected, "agy", "Subject", "Body", "request", null, null, null )

        then:
        retry == sent
        0 * messages.insert( _, _ )
        0 * events.publish( _ )
    }

    private Message fixture( final Actor sender, final String recipient, final String provenance )
    {
        String id = UUID.randomUUID().toString()
        return new Message( 1, id, id, null, sender, recipient, provenance, "Subject", "Body",
                null, null, null, now, [] )
    }

    private MessageService createService( final Optional<String> credentials )
    {
        TransactionBoundary transaction = Stub() {
            inTransaction( _ ) >> { Supplier action -> action.get() }
        }
        return new MessageService( messages, projects, blueprints, tasks, transaction, events,
                Clock.fixed( now, ZoneOffset.UTC ), credentials )
    }
}
