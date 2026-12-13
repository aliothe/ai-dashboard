package se.acme.aidashboard.ui;

import se.acme.aidashboard.domain.BlockingTaskSummary;
import se.acme.aidashboard.domain.BlueprintNotActiveException;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.InvalidTaskTransitionException;
import se.acme.aidashboard.domain.PriorityGateBlockedException;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.domain.UnauthorizedModelRoleException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.jboss.resteasy.reactive.RestResponse;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;

import java.util.List;

/**
 * Maps domain exceptions thrown by {@code /ui/api} endpoints into structured JSON Problem Details responses.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
public final class UiErrorMappers
{
    /**
     * Structured JSON error payload returned to the browser UI.
     *
     * @param title short error title
     * @param status HTTP status code
     * @param detail detailed explanation
     * @param activePriorityTier active priority tier when blocked by the priority gate, or {@code null}
     * @param blockingTasks blocking higher-priority tasks when applicable
     * @param allowedModelIds authorized model IDs when role authorization fails
     */
    public record ErrorBody(
            String title,
            int status,
            String detail,
            String activePriorityTier,
            List<BlockingTaskSummary> blockingTasks,
            List<String> allowedModelIds )
    {
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapNotFound( final ResourceNotFoundException e )
    {
        return build( Response.Status.NOT_FOUND, "Resource not found", e.getMessage(), null, List.of(), List.of() );
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapValidation( final DomainValidationException e )
    {
        return build( Response.Status.BAD_REQUEST, "Validation failed", e.getMessage(), null, List.of(), List.of() );
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapInvalidTransition( final InvalidTaskTransitionException e )
    {
        return build( Response.Status.CONFLICT, "Invalid task transition", e.getMessage(), null, List.of(), List.of() );
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapBlueprintNotActive( final BlueprintNotActiveException e )
    {
        return build( Response.Status.CONFLICT, "Blueprint not active", e.getMessage(), null, List.of(), List.of() );
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapPriorityGate( final PriorityGateBlockedException e )
    {
        return build(
                Response.Status.CONFLICT,
                "Priority gate blocked",
                e.getMessage(),
                e.activePriority().label(),
                e.blockingTasks(),
                List.of() );
    }

    @ServerExceptionMapper
    public RestResponse<ErrorBody> mapUnauthorizedModel( final UnauthorizedModelRoleException e )
    {
        return build(
                Response.Status.FORBIDDEN,
                "Unauthorized model for role",
                e.getMessage(),
                null,
                List.of(),
                e.allowedModelIds() );
    }

    private static RestResponse<ErrorBody> build(
            final Response.Status status,
            final String title,
            final String detail,
            final String activePriorityTier,
            final List<BlockingTaskSummary> blockingTasks,
            final List<String> allowedModelIds )
    {
        final ErrorBody body = new ErrorBody(
                title, status.getStatusCode(), detail, activePriorityTier, blockingTasks, allowedModelIds );
        return RestResponse.ResponseBuilder
                .create( status, body )
                .type( MediaType.APPLICATION_JSON_TYPE )
                .build();
    }
}
