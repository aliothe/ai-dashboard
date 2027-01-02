package se.acme.aidashboard.mcp;

import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.InvalidTaskTransitionException;
import se.acme.aidashboard.domain.BlueprintNotActiveException;
import se.acme.aidashboard.domain.PriorityGateBlockedException;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.UnauthorizedModelRoleException;
import io.quarkiverse.mcp.server.ToolCallException;

import java.util.Optional;
import java.util.function.Supplier;

/**
 * Translates domain exceptions into MCP {@link ToolCallException} responses so AI agents receive actionable error
 * feedback without breaking the JSON-RPC transport.
 *
 * <p>Thread safety: Stateless utility class.</p>
 */
final class McpToolExecutor
{
    private McpToolExecutor()
    {
    }

    static <T> T createDraft( final Optional<Boolean> startImmediately, final Supplier<T> create )
    {
        if( startImmediately.orElse( false ) )
        {
            throw new ToolCallException( "MCP creates drafts only. Ask the operator to approve the blueprint." );
        }
        return run( create );
    }

    static <T> T run( final Supplier<T> action )
    {
        try
        {
            return action.get();
        }
        catch( final PriorityGateBlockedException
                | BlueprintNotActiveException
                | UnauthorizedModelRoleException
                | DomainValidationException
                | ResourceNotFoundException
                | InvalidTaskTransitionException e )
        {
            throw new ToolCallException( e.getMessage() );
        }
    }
}
