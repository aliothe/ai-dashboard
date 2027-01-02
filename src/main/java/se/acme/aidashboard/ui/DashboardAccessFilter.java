package se.acme.aidashboard.ui;

import io.vertx.core.http.HttpServerRequest;
import jakarta.annotation.Priority;
import jakarta.inject.Inject;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ResourceInfo;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;

import java.util.Map;

@Provider
@OperatorEndpoint
@Priority( Priorities.AUTHENTICATION )
public final class DashboardAccessFilter implements ContainerRequestFilter
{
    private final DashboardAccess access;

    @Context
    HttpServerRequest request;

    @Context
    ResourceInfo resourceInfo;

    @Inject
    DashboardAccessFilter( final DashboardAccess access )
    {
        this.access = access;
    }

    @Override
    public void filter( final ContainerRequestContext context )
    {
        final boolean hook = resourceInfo.getResourceMethod().isAnnotationPresent( HookEndpoint.class );
        request.response().putHeader( "Cache-Control", "no-store" );
        final int rejection = access.rejectionStatus( request, hook );
        if( rejection == 0 )
        {
            return;
        }
        final Response.ResponseBuilder response = Response.status( rejection ).type( MediaType.APPLICATION_JSON );
        if( rejection == 401 )
        {
            response.header( "WWW-Authenticate", hook ? DashboardAccess.BEARER_CHALLENGE : DashboardAccess.BASIC_CHALLENGE );
            response.entity( Map.of( "detail", hook ? "Hook credentials are required." : "Operator credentials are required." ) );
        }
        else
        {
            response.entity( Map.of( "detail", "Request failed dashboard origin or CSRF validation." ) );
        }
        context.abortWith( response.build() );
    }
}
