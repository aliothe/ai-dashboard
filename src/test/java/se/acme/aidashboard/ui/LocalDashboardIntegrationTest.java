package se.acme.aidashboard.ui;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.nullValue;

@QuarkusTest
@TestProfile( LocalDashboardIntegrationTest.LocalProfile.class )
final class LocalDashboardIntegrationTest
{
    public static final class LocalProfile implements QuarkusTestProfile
    {
        @Override
        public Map<String, String> getConfigOverrides()
        {
            return Map.of(
                    "dashboard.operator.secret", "",
                    "dashboard.hook.secret", "" );
        }
    }

    @Test
    void allowsLocalBrowserAndHookAccessAndKeepsRequestGuards()
    {
        given().get( "/" ).then().statusCode( 200 ).header( "WWW-Authenticate", nullValue() );
        given().get( "/ui/api/projects" ).then().statusCode( 200 );
        given().header( "Origin", "https://other.test" ).get( "/ui/api/projects" ).then().statusCode( 403 );
        given().contentType( "application/json" ).body( "{}" ).post( "/ui/api/projects" ).then().statusCode( 403 );
        given().contentType( "application/json" ).body( "{}" ).post( "/ui/api/harness/approvals/end" ).then().statusCode( 200 );
        given().header( "Origin", "http://127.0.0.1:8080" ).contentType( "application/json" ).body( "{}" )
                .post( "/ui/api/harness/approvals/end" ).then().statusCode( 403 );
        given().header( "Sec-Fetch-Site", "same-origin" ).contentType( "application/json" ).body( "{}" )
                .post( "/ui/api/harness/approvals/end" ).then().statusCode( 403 );
        given().contentType( "application/json" ).body( "{}" ).post( "/mcp" ).then().statusCode( 401 );
    }
}
