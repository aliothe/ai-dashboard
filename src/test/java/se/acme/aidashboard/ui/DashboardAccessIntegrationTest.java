package se.acme.aidashboard.ui;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.startsWith;

@QuarkusTest
final class DashboardAccessIntegrationTest
{
    private static final String OPERATOR = "Basic " + Base64.getEncoder().encodeToString(
            "operator:operator-fixture-0123456789-abcdefghijk".getBytes( StandardCharsets.UTF_8 ) );
    private static final String HOOK = "Bearer hook-fixture-0123456789-abcdefghijk";
    private static final String MCP = "Bearer mcp-fixture-0123456789-abcdefghijk";
    private static final String APPROVALS = "/ui/api/harness/approvals";
    private static final String SETTINGS = APPROVALS + "/settings";

    @Test
    void requiresOperatorCredentialsForTheBrowserShellAndApi()
    {
        for( final String path : List.of( "/", "/index.html", "/js/main.js", "/styles/tokens.css",
                "/ui/api/projects", "/ui/api/events", SETTINGS ) )
        {
            given().get( path ).then().statusCode( 401 ).header( "WWW-Authenticate", startsWith( "Basic " ) );
        }
        request( OPERATOR ).get( "/" ).then().statusCode( 200 ).header( "Cache-Control", "no-store" );
        request( OPERATOR ).get( SETTINGS ).then().statusCode( 200 );
        request( HOOK ).get( SETTINGS ).then().statusCode( 401 );
        request( MCP ).get( SETTINGS ).then().statusCode( 401 );
    }

    @Test
    void restrictsHookLifecycleEndpointsToTheHookBearer()
    {
        for( final String operation : List.of( "/start", "/wait", "/end" ) )
        {
            given().contentType( "application/json" ).body( "{}" ).post( APPROVALS + operation )
                    .then().statusCode( 401 ).header( "WWW-Authenticate", startsWith( "Bearer " ) );
            request( OPERATOR ).body( "{}" ).post( APPROVALS + operation ).then().statusCode( 401 );
            request( MCP ).body( "{}" ).post( APPROVALS + operation ).then().statusCode( 401 );
        }
        request( HOOK ).body( "{}" ).post( APPROVALS + "/end" ).then().statusCode( 200 );
    }

    @Test
    void restrictsMcpToMcpCredentials()
    {
        final Map<String, Object> initialize = Map.of(
                "jsonrpc", "2.0", "id", "1", "method", "initialize",
                "params", Map.of(
                        "protocolVersion", "2025-03-26", "capabilities", Map.of(),
                        "clientInfo", Map.of( "name", "access-test", "version", "1.0" ) ) );
        for( final String authorization : List.of( OPERATOR, HOOK, MCP ) )
        {
            request( authorization ).accept( "application/json, text/event-stream" )
                    .body( initialize ).post( "/mcp" ).then().statusCode( MCP.equals( authorization ) ? 200 : 401 );
        }
    }

    @Test
    void rejectsCrossOriginRequestsAndRequiresBothApprovalMutationHeaders()
    {
        final Response settings = request( OPERATOR ).get( SETTINGS ).then().statusCode( 200 ).extract().response();
        final String csrfToken = settings.jsonPath().getString( "csrfToken" );
        final Map<String, Boolean> change = Map.of( "interactiveEnabled", settings.jsonPath().getBoolean( "interactiveEnabled" ) );

        request( OPERATOR ).header( "X-Dashboard-Token", csrfToken )
                .body( change ).put( SETTINGS ).then().statusCode( 403 );
        request( OPERATOR ).header( "X-Dashboard-Request", "1" )
                .body( change ).put( SETTINGS ).then().statusCode( 403 );
        request( OPERATOR ).header( "X-Dashboard-Request", "1" ).header( "X-Dashboard-Token", csrfToken )
                .header( "Origin", "http://other.test" ).body( change ).put( SETTINGS ).then().statusCode( 403 );
        request( OPERATOR ).header( "Sec-Fetch-Site", "cross-site" ).get( SETTINGS ).then().statusCode( 403 );
        request( OPERATOR ).header( "X-Dashboard-Request", "1" ).header( "X-Dashboard-Token", csrfToken )
                .body( change ).put( SETTINGS ).then().statusCode( 200 );
    }

    private static RequestSpecification request( final String authorization )
    {
        return given().contentType( "application/json" ).header( "Authorization", authorization );
    }
}
