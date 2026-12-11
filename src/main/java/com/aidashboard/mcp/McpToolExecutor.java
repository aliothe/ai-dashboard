package com.aidashboard.mcp;

import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.InvalidTaskTransitionException;
import com.aidashboard.domain.BlueprintNotActiveException;
import com.aidashboard.domain.PriorityGateBlockedException;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.domain.UnauthorizedModelRoleException;
import io.quarkiverse.mcp.server.ToolCallException;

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
