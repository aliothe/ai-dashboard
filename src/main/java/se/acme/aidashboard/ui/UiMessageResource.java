package se.acme.aidashboard.ui;

import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Message;
import se.acme.aidashboard.service.AgentPresence;
import se.acme.aidashboard.service.MessageService;

import java.util.List;

/**
 * Serves the local operator inbox under the dashboard's request guards.
 *
 * <p>Thread safety: Stateless. The injected services manage concurrent requests.</p>
 */
@OperatorEndpoint
@Path( "/ui/api/messages" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiMessageResource
{
    private static final Message.Actor OPERATOR = Message.Actor.operator();

    private final MessageService messages;
    private final AgentPresence agents;

    @Inject
    UiMessageResource( final MessageService messages, final AgentPresence agents )
    {
        this.messages = messages;
        this.agents = agents;
    }

    /**
     * Lists a page of messages for the operator.
     *
     * @param folder inbox, sent, or all messages
     * @param afterSequence exclusive sequence cursor
     * @param limit maximum page size
     * @return the selected messages in increasing sequence order
     */
    @GET
    public List<Message> list(
            @QueryParam( "folder" ) @DefaultValue( "all" ) final String folder,
            @QueryParam( "afterSequence" ) @DefaultValue( "0" ) final long afterSequence,
            @QueryParam( "limit" ) @DefaultValue( "100" ) final int limit )
    {
        return messages.list( OPERATOR, folder, afterSequence, limit );
    }

    /**
     * Lists agent activity visible to the operator.
     *
     * @return available activity records for display
     */
    @GET
    @Path( "/agents" )
    public List<AgentPresence.Activity> listAgents()
    {
        return agents.list( OPERATOR );
    }

    /**
     * Sends a message under the operator identity.
     *
     * @param request message content and optional work references
     * @return the stored message
     * @throws DomainValidationException if the request body is missing
     */
    @POST
    public Message send( final SendRequest request )
    {
        if( request == null )
        {
            throw new DomainValidationException( "A message request body is required" );
        }
        return messages.send( OPERATOR, request.recipient(), request.subject(), request.body(), request.requestId(),
                request.projectId(), request.blueprintId(), request.taskId() );
    }

    /**
     * Replies to a message as the operator.
     *
     * @param id parent message ID
     * @param request reply content and idempotency key
     * @return the stored reply
     * @throws DomainValidationException if the request body is missing
     */
    @POST
    @Path( "/{id}/reply" )
    public Message reply( @PathParam( "id" ) final String id, final ReplyRequest request )
    {
        if( request == null )
        {
            throw new DomainValidationException( "A reply request body is required" );
        }
        return messages.reply( OPERATOR, id, request.body(), request.requestId() );
    }

    /**
     * Acknowledges an incoming message as the operator.
     *
     * @param id message ID
     * @return the message with its current acknowledgements
     */
    @POST
    @Path( "/{id}/acknowledge" )
    @Consumes( MediaType.WILDCARD )
    public Message acknowledge( @PathParam( "id" ) final String id )
    {
        return messages.acknowledge( OPERATOR, id );
    }

    /**
     * Holds fields supplied when sending an operator message.
     *
     * @param recipient durable recipient address
     * @param subject message subject
     * @param body plain-text message body
     * @param requestId idempotency key
     * @param projectId optional project reference
     * @param blueprintId optional blueprint reference
     * @param taskId optional task reference
     */
    public record SendRequest(
            String recipient, String subject, String body, String requestId, String projectId, String blueprintId, String taskId )
    {
    }

    /**
     * Holds fields supplied when replying to a message.
     *
     * @param body plain-text reply body
     * @param requestId idempotency key
     */
    public record ReplyRequest( String body, String requestId )
    {
    }
}
