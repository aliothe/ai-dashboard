package se.acme.aidashboard.mcp;

import io.quarkiverse.mcp.server.runtime.ConnectionManager;
import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpHeaders;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import static io.quarkiverse.mcp.server.http.runtime.StreamableHttpMcpMessageHandler.MCP_SESSION_ID_HEADER;

@Singleton
final class McpHttpAuthentication
{
    static final String PRINCIPAL = McpHttpAuthentication.class.getName() + ".principal";

    private static final Pattern LOOPBACK = Pattern.compile(
            "(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]{1,5})?", Pattern.CASE_INSENSITIVE );
    private final McpCredentials credentials;
    private final ConnectionManager connections;
    private final Vertx vertx;
    private final String endpoint;
    private final Map<String, String> sessionOwners = new ConcurrentHashMap<>();
    private long cleanupTimer = -1;

    @Inject
    McpHttpAuthentication(
            final McpCredentials credentials,
            final ConnectionManager connections,
            final Vertx vertx,
            @ConfigProperty( name = "quarkus.mcp.server.http.root-path", defaultValue = "/mcp" ) final String endpoint,
            @ConfigProperty( name = "quarkus.http.root-path", defaultValue = "/" ) final String root )
    {
        this.credentials = credentials;
        this.connections = connections;
        this.vertx = vertx;
        this.endpoint = endpoint.startsWith( "/" ) ? endpoint : root.replaceFirst( "/$", "" ) + "/" + endpoint;
    }

    void register( @Observes final Filters filters )
    {
        Logger.getLogger( McpHttpAuthentication.class ).info( credentials.localMode()
                ? "MCP single-user mode enabled. Loopback clients can report unverified agent identities."
                : "MCP bearer authentication enabled." );
        filters.register( this::authenticate, 100 );
        cleanupTimer = vertx.setPeriodic( 60_000, ignored -> sessionOwners.keySet().removeIf( id -> !connections.has( id ) ) );
    }

    @PreDestroy
    void stopCleanup()
    {
        if( cleanupTimer != -1 )
        {
            vertx.cancelTimer( cleanupTimer );
        }
    }

    private static boolean isLocalClient( final HttpServerRequest request )
    {
        final String address = request.remoteAddress().hostAddress();
        final InetAddress peer = address == null ? null : io.netty.util.NetUtil.createInetAddressFromIpAddressString( address );
        return peer != null && peer.isLoopbackAddress()
                && request.authority() != null && LOOPBACK.matcher( request.authority().toString() ).matches()
                && !request.headers().contains( "Origin" ) && !request.headers().contains( "Sec-Fetch-Site" );
    }

    private void authenticate( final RoutingContext context )
    {
        final String path = context.normalizedPath();
        if( !endpoint.equals( path ) && !path.startsWith( endpoint + "/" ) )
        {
            context.next();
            return;
        }

        final List<String> authorization = context.request().headers().getAll( HttpHeaders.AUTHORIZATION );
        final McpCredentials.Principal principal;
        if( credentials.localMode() )
        {
            if( !isLocalClient( context.request() ) )
            {
                context.response().setStatusCode( 403 ).end();
                return;
            }
            principal = authorization.isEmpty() ? McpCredentials.LocalClient.INSTANCE : null;
        }
        else
        {
            principal = credentials.authenticate( authorization );
        }
        if( principal == null )
        {
            context.response().putHeader( "WWW-Authenticate", "Bearer" ).setStatusCode( 401 ).end();
            return;
        }

        // The MCP extension also registers the legacy SSE transport under this path.
        if( !endpoint.equals( path ) && !( endpoint + "/" ).equals( path ) )
        {
            context.response().setStatusCode( 404 ).end();
            return;
        }

        final List<String> sessions = context.request().headers().getAll( MCP_SESSION_ID_HEADER );
        if( sessions.size() > 1 || ( !sessions.isEmpty() && sessions.getFirst().isBlank() ) )
        {
            context.response().setStatusCode( 400 ).end();
            return;
        }
        if( !sessions.isEmpty() )
        {
            final String sessionId = sessions.getFirst();
            final String sessionOwner = sessionOwners.get( sessionId );
            if( sessionOwner == null || !connections.has( sessionId ) )
            {
                context.response().setStatusCode( 404 ).end();
                return;
            }
            if( !sessionOwner.equals( principal.principalId() ) )
            {
                context.response().setStatusCode( 403 ).end();
                return;
            }
        }
        else if( HttpMethod.POST.equals( context.request().method() ) )
        {
            context.addHeadersEndHandler( ignored ->
            {
                final String sessionId = context.response().headers().get( MCP_SESSION_ID_HEADER );
                if( sessionId != null && connections.has( sessionId ) )
                {
                    sessionOwners.putIfAbsent( sessionId, principal.principalId() );
                }
            } );
        }
        context.put( PRINCIPAL, principal );
        context.next();
    }
}
