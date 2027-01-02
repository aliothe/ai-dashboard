package se.acme.aidashboard.mcp;

import io.quarkiverse.mcp.server.ToolCallException;
import io.quarkus.vertx.http.runtime.CurrentVertxRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.Message;

import java.util.Optional;

@Singleton
final class McpAccess
{
    private static final String DENIED = "The authenticated MCP principal is not authorized for this action.";

    private final CurrentVertxRequest request;

    @Inject
    McpAccess( final CurrentVertxRequest request )
    {
        this.request = request;
    }

    void requireProjectWrite()
    {
        if( !credential().projectWrite() )
        {
            throw new ToolCallException( DENIED );
        }
    }

    String requireActor( final String agentId, final AgentRole role, final String modelId )
    {
        final McpCredentials.Principal caller = credential();
        if( caller instanceof McpCredentials.Credential principal && !isDirectActor( principal, agentId, role, modelId ) )
        {
            throw new ToolCallException( DENIED );
        }
        return caller.principalId();
    }

    String requireWorker(
            final BlueprintId blueprintId, final String agentId, final AgentRole role, final String modelId )
    {
        final McpCredentials.Principal caller = credential();
        if( caller instanceof McpCredentials.Credential principal )
        {
            return requireWorker( principal, blueprintId, agentId, role, modelId );
        }
        return caller.principalId();
    }

    static String requireWorker(
            final McpCredentials.Credential principal, final BlueprintId blueprintId, final String agentId,
            final AgentRole role, final String modelId )
    {
        if( isDirectActor( principal, agentId, role, modelId ) )
        {
            return principal.principalId();
        }
        if( role == AgentRole.CODER || role == AgentRole.REVIEWER )
        {
            for( final McpCredentials.Delegation grant : principal.delegations() )
            {
                if( grant.blueprintId().equals( blueprintId ) && grant.agentId().equals( agentId )
                        && grant.role() == role && grant.modelId().equals( modelId ) )
                {
                    return principal.principalId();
                }
            }
        }
        throw new ToolCallException( DENIED );
    }

    private static boolean isDirectActor(
            final McpCredentials.Credential principal, final String agentId, final AgentRole role, final String modelId )
    {
        return principal.principalId().equals( agentId )
                && principal.actors().stream()
                        .anyMatch( actor -> actor.role() == role && actor.modelId().equals( modelId ) );
    }

    Message.Actor messageWriter( final Optional<String> address, final Optional<String> sessionLabel )
    {
        final McpCredentials.Principal caller = credential();
        if( caller instanceof McpCredentials.Credential principal && !principal.projectWrite()
                && principal.actors().isEmpty() && principal.delegations().isEmpty() )
        {
            throw new ToolCallException( DENIED );
        }
        return messageActor( caller, address, sessionLabel );
    }

    Message.Actor messageActor( final Optional<String> address, final Optional<String> sessionLabel )
    {
        return messageActor( credential(), address, sessionLabel );
    }

    private static Message.Actor messageActor(
            final McpCredentials.Principal caller, final Optional<String> address, final Optional<String> sessionLabel )
    {
        if( caller instanceof McpCredentials.Credential principal )
        {
            if( address.isPresent() && !principal.principalId().equals( address.get() ) )
            {
                throw new ToolCallException( DENIED );
            }
            return Message.Actor.authenticated( principal.principalId(), sessionLabel.orElse( null ) );
        }
        return Message.Actor.local( address.orElseThrow( () ->
                new DomainValidationException( "Address is required in local MCP mode." ) ), sessionLabel.orElse( null ) );
    }

    private McpCredentials.Principal credential()
    {
        final RoutingContext context = request.getCurrent();
        final McpCredentials.Principal credential = context == null ? null : context.get( McpHttpAuthentication.PRINCIPAL );
        if( credential == null )
        {
            throw new ToolCallException( DENIED );
        }
        return credential;
    }
}
