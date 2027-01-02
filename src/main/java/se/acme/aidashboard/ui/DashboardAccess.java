package se.acme.aidashboard.ui;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.http.HttpServerRequest;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

@ApplicationScoped
final class DashboardAccess
{
    static final String BASIC_CHALLENGE = "Basic realm=\"AI Dashboard\", charset=\"UTF-8\"";
    static final String BEARER_CHALLENGE = "Bearer realm=\"AI Dashboard hooks\"";
    private static final Pattern LOOPBACK_AUTHORITY = Pattern.compile( "(?:127\\.0\\.0\\.1|localhost|\\[::1\\])(?::[0-9]{1,5})?" );
    private final boolean requireOperatorLogin;
    private final boolean requireHookAuth;
    private final String operatorAuthorization;
    private final String hookAuthorization;

    @Inject
    DashboardAccess(
            @ConfigProperty( name = "dashboard.operator.secret" ) final Optional<String> operatorSecret,
            @ConfigProperty( name = "dashboard.hook.secret" ) final Optional<String> hookSecret )
    {
        final Optional<String> operator = operatorSecret.filter( secret -> !secret.isBlank() );
        final Optional<String> hook = hookSecret.filter( secret -> !secret.isBlank() );
        final boolean duplicate = operator.isPresent() && operator.equals( hook );
        requireOperatorLogin = operatorSecret.isPresent();
        requireHookAuth = hookSecret.isPresent();
        operatorAuthorization = duplicate ? null : operator.map( secret -> "Basic " + Base64.getEncoder().encodeToString(
                ( "operator:" + secret ).getBytes( StandardCharsets.UTF_8 ) ) ).orElse( null );
        hookAuthorization = duplicate ? null : hook.map( secret -> "Bearer " + secret ).orElse( null );
    }

    void protectBrowserShell( @Observes final Filters filters )
    {
        filters.register( this::filterBrowserShell, 100 );
    }

    private void filterBrowserShell( final RoutingContext context )
    {
        final String path = context.normalizedPath();
        if( !path.equals( "/" ) && !path.equals( "/index.html" ) && !path.startsWith( "/js/" ) && !path.startsWith( "/styles/" ) )
        {
            context.next();
            return;
        }
        context.response().putHeader( "Cache-Control", "no-store" );
        final int rejection = rejectionStatus( context.request(), false );
        if( rejection == 0 )
        {
            context.next();
            return;
        }
        if( rejection == 401 )
        {
            context.response().putHeader( "WWW-Authenticate", BASIC_CHALLENGE );
        }
        context.response().setStatusCode( rejection ).end();
    }

    int rejectionStatus( final HttpServerRequest request, final boolean hook )
    {
        final InetAddress peer = request.remoteAddress().hostAddress() == null
                ? null : io.netty.util.NetUtil.createInetAddressFromIpAddressString( request.remoteAddress().hostAddress() );
        final String authority = request.authority() == null ? "" : request.authority().toString().toLowerCase( Locale.ROOT );
        if( peer == null || !peer.isLoopbackAddress() || !LOOPBACK_AUTHORITY.matcher( authority ).matches() )
        {
            return 403;
        }
        if( hook ? requireHookAuth : requireOperatorLogin )
        {
            final String expected = hook ? hookAuthorization : operatorAuthorization;
            final List<String> supplied = request.headers().getAll( "Authorization" );
            if( expected == null || supplied.size() != 1 || !MessageDigest.isEqual(
                    expected.getBytes( StandardCharsets.UTF_8 ), supplied.getFirst().getBytes( StandardCharsets.UTF_8 ) ) )
            {
                return 401;
            }
        }
        final List<String> origins = request.headers().getAll( "Origin" );
        final List<String> fetchSites = request.headers().getAll( "Sec-Fetch-Site" );
        if( hook && ( !origins.isEmpty() || !fetchSites.isEmpty() ) )
        {
            return 403;
        }
        if( !origins.isEmpty() && !origins.equals( List.of( request.scheme() + "://" + authority ) )
                || !fetchSites.isEmpty() && !fetchSites.equals( List.of( "same-origin" ) ) && !fetchSites.equals( List.of( "none" ) ) )
        {
            return 403;
        }
        if( !hook && !HttpMethod.GET.equals( request.method() ) && !HttpMethod.HEAD.equals( request.method() )
                && !request.headers().getAll( "X-Dashboard-Request" ).equals( List.of( "1" ) ) )
        {
            return 403;
        }
        return 0;
    }
}
