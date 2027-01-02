package se.acme.aidashboard.service;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Message;
import se.acme.aidashboard.domain.Message.Actor;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.persistence.MessageStore;
import se.acme.aidashboard.persistence.ProjectStore;
import se.acme.aidashboard.persistence.TaskStore;
import se.acme.aidashboard.persistence.TransactionBoundary;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import static se.acme.aidashboard.domain.Message.Actor.AUTHENTICATED;
import static se.acme.aidashboard.domain.Message.Actor.BROADCAST;
import static se.acme.aidashboard.domain.Message.Actor.LOCAL_UNVERIFIED;
import static se.acme.aidashboard.domain.Message.Actor.OPERATOR;
import static se.acme.aidashboard.domain.Message.Actor.OPERATOR_ADDRESS;

/**
 * Coordinates durable messaging for actors established by the transport.
 *
 * <p>Each write validates the actor and references in the same transaction as the mutation.
 * The service publishes a content-free notification when the transaction commits.</p>
 */
@ApplicationScoped
public final class MessageService
{
    private static final String HIDDEN_MESSAGE = "Message is not available in this mailbox";
    private static final int MAX_SUBJECT = 200;
    private static final int MAX_BODY = 8000;
    private static final int MAX_REQUEST_ID = 128;

    private final MessageStore messages;
    private final ProjectStore projects;
    private final BlueprintStore blueprints;
    private final TaskStore tasks;
    private final TransactionBoundary transactions;
    private final DashboardEventPublisher events;
    private final Clock clock;
    private final String activeAgentProvenance;

    @Inject
    MessageService(
            final MessageStore messages, final ProjectStore projects, final BlueprintStore blueprints,
            final TaskStore tasks, final TransactionBoundary transactions, final DashboardEventPublisher events,
            final Clock clock, @ConfigProperty( name = "dashboard.mcp.credentials" ) final Optional<String> credentials )
    {
        this.messages = Objects.requireNonNull( messages );
        this.projects = Objects.requireNonNull( projects );
        this.blueprints = Objects.requireNonNull( blueprints );
        this.tasks = Objects.requireNonNull( tasks );
        this.transactions = Objects.requireNonNull( transactions );
        this.events = Objects.requireNonNull( events );
        this.clock = Objects.requireNonNull( clock );
        activeAgentProvenance = credentials.isPresent() ? AUTHENTICATED : LOCAL_UNVERIFIED;
    }

    /**
     * Stores a message for one mailbox or broadcasts it.
     *
     * @param actor established sender identity
     * @param recipient durable recipient address or {@code *}
     * @param subject short subject
     * @param body plain-text content
     * @param requestId stable idempotency key for this operation
     * @param projectId optional project identifier
     * @param blueprintId optional blueprint identifier
     * @param taskId optional task identifier
     * @return the stored message, including on an identical retry
     * @throws DomainValidationException if the payload or references are invalid
     */
    public Message send(
            final Actor actor, final String recipient, final String subject, final String body, final String requestId,
            final String projectId, final String blueprintId, final String taskId )
    {
        final String target = BROADCAST.equals( recipient ) ? BROADCAST : Actor.requireMailbox( recipient );
        final String provenance = recipientProvenance( actor, target );
        if( target.equals( actor.address() ) && actor.provenance().equals( provenance ) )
        {
            throw new DomainValidationException( "Choose a mailbox other than your own" );
        }
        final String safeSubject = validateText( subject, "subject", MAX_SUBJECT, false );
        final String safeBody = validateText( body, "body", MAX_BODY, true );
        validateText( requestId, "requestId", MAX_REQUEST_ID, false );
        return publish( transactions.inTransaction( () ->
        {
            final References references = resolveReferences( projectId, blueprintId, taskId );
            final String id = UUID.randomUUID().toString();
            return insert( new Message( 0, id, id, null, actor, target, provenance, safeSubject, safeBody,
                    references.projectId(), references.blueprintId(), references.taskId(), clock.instant(), List.of() ),
                    requestId );
        } ) );
    }

    /**
     * Stores a directed reply with the parent's subject and work references.
     *
     * @param actor established sender identity
     * @param messageId message to reply to
     * @param body reply content
     * @param requestId stable idempotency key for this reply
     * @return the stored reply, including on an identical retry
     * @throws DomainValidationException if the actor does not participate in the message or the payload is invalid
     */
    public Message reply( final Actor actor, final String messageId, final String body, final String requestId )
    {
        final String id = parseMessageId( messageId );
        final String safeBody = validateText( body, "body", MAX_BODY, true );
        validateText( requestId, "requestId", MAX_REQUEST_ID, false );
        return publish( transactions.inTransaction( () ->
        {
            final Message parent = find( id, actor );
            final boolean sender = sentBy( parent, actor );
            if( !sender && !addressedTo( parent, actor ) )
            {
                throw new DomainValidationException( HIDDEN_MESSAGE );
            }
            final String target = sender ? parent.recipient() : parent.sender().address();
            final String provenance = sender ? parent.recipientProvenance() : parent.sender().provenance();
            if( BROADCAST.equals( target ) )
            {
                throw new DomainValidationException( "Send a new broadcast to address the full inbox audience" );
            }
            if( OPERATOR.equals( actor.provenance() ) && !OPERATOR.equals( provenance )
                    && !activeAgentProvenance.equals( provenance ) )
            {
                throw new DomainValidationException( "The recipient mailbox uses a different authentication mode" );
            }

            return insert( new Message( 0, UUID.randomUUID().toString(), parent.threadId(), parent.id(),
                    actor, target, provenance, parent.subject(), safeBody, parent.projectId(), parent.blueprintId(),
                    parent.taskId(), clock.instant(), List.of() ), requestId );
        } ) );
    }

    /**
     * Records receipt by the addressed mailbox.
     *
     * @param actor established recipient identity
     * @param messageId message to acknowledge
     * @return the message with current acknowledgement state
     * @throws DomainValidationException if the message cannot be acknowledged by this mailbox
     */
    public Message acknowledge( final Actor actor, final String messageId )
    {
        final String id = parseMessageId( messageId );
        return publish( transactions.inTransaction( () ->
        {
            final Message message = find( id, actor );
            if( sentBy( message, actor ) || !addressedTo( message, actor ) )
            {
                throw new DomainValidationException( HIDDEN_MESSAGE );
            }
            final boolean changed = messages.acknowledge( id, actor, clock.instant() );
            return new Mutation( changed ? find( id, actor ) : message, changed );
        } ) );
    }

    /**
     * Lists a bounded page in increasing sequence order.
     *
     * @param actor established reader identity
     * @param folder {@code inbox}, {@code sent}, or {@code all} for the operator
     * @param afterSequence exclusive pagination cursor, starting at zero
     * @param limit page size between 1 and 100
     * @return immutable page of visible messages
     * @throws DomainValidationException if the folder or cursor is invalid for this actor
     */
    public List<Message> list( final Actor actor, final String folder, final long afterSequence, final int limit )
    {
        if( !( "inbox".equals( folder ) || "sent".equals( folder )
                || "all".equals( folder ) && OPERATOR.equals( actor.provenance() ) ) )
        {
            throw new DomainValidationException( "Invalid messaging folder" );
        }
        if( afterSequence < 0 || limit < 1 || limit > 100 )
        {
            throw new DomainValidationException( "Use a nonnegative cursor and a page size between 1 and 100" );
        }
        return List.copyOf( messages.list( actor, folder, afterSequence, limit ) );
    }

    private Mutation insert( final Message message, final String requestId )
    {
        final Optional<Message> retry = messages.findByRequest( message.sender(), requestId );
        if( retry.isEmpty() )
        {
            return new Mutation( messages.insert( message, requestId ), true );
        }
        final Message previous = retry.orElseThrow();
        if( !Objects.equals( previous.parentId(), message.parentId() )
                || !previous.recipient().equals( message.recipient() )
                || !Objects.equals( previous.recipientProvenance(), message.recipientProvenance() )
                || !previous.subject().equals( message.subject() )
                || !previous.body().equals( message.body() )
                || !Objects.equals( previous.projectId(), message.projectId() )
                || !Objects.equals( previous.blueprintId(), message.blueprintId() )
                || !Objects.equals( previous.taskId(), message.taskId() ) )
        {
            throw new DomainValidationException( "The request ID already belongs to a different message" );
        }
        return new Mutation( previous, false );
    }

    private Message publish( final Mutation mutation )
    {
        if( mutation.changed() )
        {
            final Instant now = clock.instant();
            events.publish( DashboardEvent.of( "message.updated", null, null, null, "Messaging inbox updated", now ) );
        }
        return mutation.message();
    }

    private Message find( final String id, final Actor actor )
    {
        return messages.findById( id, actor )
                .orElseThrow( () -> new DomainValidationException( HIDDEN_MESSAGE ) );
    }

    static boolean sentBy( final Message message, final Actor actor )
    {
        return message.sender().provenance().equals( actor.provenance() )
                && message.sender().address().equals( actor.address() );
    }

    static boolean addressedTo( final Message message, final Actor actor )
    {
        return ( BROADCAST.equals( message.recipient() ) || message.recipient().equals( actor.address() ) )
                && ( message.recipientProvenance() == null || message.recipientProvenance().equals( actor.provenance() ) );
    }

    private String recipientProvenance( final Actor actor, final String recipient )
    {
        if( OPERATOR_ADDRESS.equals( recipient ) )
        {
            return OPERATOR;
        }
        if( OPERATOR.equals( actor.provenance() ) )
        {
            return BROADCAST.equals( recipient ) ? null : activeAgentProvenance;
        }
        return actor.provenance();
    }

    private References resolveReferences( final String project, final String blueprint, final String task )
    {
        final ProjectId givenProject = project == null ? null : ProjectId.parse( project );
        BlueprintId resolvedBlueprint = blueprint == null ? null : BlueprintId.parse( blueprint );
        final TaskId requestedTask = task == null ? null : TaskId.parse( task );
        if( requestedTask != null )
        {
            final BlueprintId owner = tasks.findById( requestedTask )
                    .orElseThrow( () -> new DomainValidationException( "Referenced task does not exist" ) ).blueprintId();
            if( resolvedBlueprint != null && !resolvedBlueprint.equals( owner ) )
            {
                throw new DomainValidationException( "Referenced task belongs to a different blueprint" );
            }
            resolvedBlueprint = owner;
        }

        ProjectId resolvedProject = givenProject;
        if( resolvedBlueprint != null )
        {
            final ProjectId owner = blueprints.findById( resolvedBlueprint )
                    .map( Blueprint::projectId )
                    .orElseThrow( () -> new DomainValidationException( "Referenced blueprint does not exist" ) );
            if( givenProject != null && !givenProject.equals( owner ) )
            {
                throw new DomainValidationException( "Referenced blueprint belongs to a different project" );
            }
            resolvedProject = owner;
        }
        else if( resolvedProject != null && projects.findById( resolvedProject ).isEmpty() )
        {
            throw new DomainValidationException( "Referenced project does not exist" );
        }
        return new References( Objects.toString( resolvedProject, null ), Objects.toString( resolvedBlueprint, null ),
                Objects.toString( requestedTask, null ) );
    }

    private static String parseMessageId( final String raw )
    {
        if( raw == null || raw.length() != 36 )
        {
            throw new DomainValidationException( "Use a valid message ID" );
        }
        try
        {
            return UUID.fromString( raw ).toString();
        }
        catch( final IllegalArgumentException e )
        {
            throw new DomainValidationException( "Use a valid message ID" );
        }
    }

    private static String validateText( final String value, final String field, final int limit, final boolean multiline )
    {
        if( value == null || value.isBlank() || value.length() > limit
                || value.codePoints().anyMatch( point -> Character.isISOControl( point )
                        && !( multiline && ( point == '\n' || point == '\r' || point == '\t' ) ) ) )
        {
            throw new DomainValidationException( "Invalid " + field + ". Use between 1 and " + limit + " characters" );
        }
        return value;
    }

    private record Mutation( Message message, boolean changed )
    {
    }

    private record References( String projectId, String blueprintId, String taskId )
    {
    }
}
