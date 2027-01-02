package se.acme.aidashboard.ui;

import io.quarkus.test.junit.QuarkusTest;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import se.acme.aidashboard.domain.Message;
import se.acme.aidashboard.service.MessageService;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;

@QuarkusTest
final class UiMessageIntegrationTest
{
    private static final String MESSAGES = "/ui/api/messages";
    private static final String OPERATE = "Basic " + Base64.getEncoder().encodeToString(
            "operator:operator-fixture-0123456789-abcdefghijk".getBytes( StandardCharsets.UTF_8 ) );
    private static final String AGENT = "Bearer mcp-fixture-0123456789-abcdefghijk";

    @Inject
    MessageService messages;

    @Test
    void appliesOperatorAuthenticationOriginAndWriteGuards()
    {
        final Map<String, String> send = Map.of( "recipient", "orch-1", "body", "Body", "subject", "Subject",
                "requestId", UUID.randomUUID().toString() );
        given().get( MESSAGES ).then().statusCode( 401 ).header( "WWW-Authenticate", startsWith( "Basic " ) );
        given().header( "Authorization", AGENT ).get( MESSAGES + "/agents" ).then().statusCode( 401 );
        operator().header( "Origin", "http://other.test" ).get( MESSAGES ).then().statusCode( 403 );
        operator().body( send ).post( MESSAGES ).then().statusCode( 403 );
        write().header( "Origin", "http://other.test" ).body( send ).post( MESSAGES ).then().statusCode( 403 );
        operator().get( MESSAGES + "/agents" ).then().statusCode( 200 ).header( "Cache-Control", "no-store" );
        operator().queryParam( "limit", 101 ).get( MESSAGES ).then().statusCode( 400 );
    }

    @Test
    void sendsRepliesAndAcknowledgesMessagesAsOperator()
    {
        final String requestId = UUID.randomUUID().toString();
        final Message inbound = messages.send( Message.Actor.authenticated( "orch-1", null ), "operator",
                "Fixture question", "Fixture body", requestId, null, null, null );
        final String inboundPath = MESSAGES + "/" + inbound.id();
        operator().queryParam( "folder", "inbox" ).queryParam( "afterSequence", inbound.sequence() - 1 )
                .queryParam( "limit", 1 ).get( MESSAGES ).then().statusCode( 200 )
                .body( "[0].id", equalTo( inbound.id() ) );

        operator().post( inboundPath + "/acknowledge" ).then().statusCode( 403 );
        write().post( inboundPath + "/acknowledge" ).then().statusCode( 200 )
                .body( "acknowledgedBy", hasItem( "operator" ) );

        final Map<String, String> reply = Map.of( "body", "Fixture reply", "requestId", requestId );
        final String replyId = write().body( reply ).post( inboundPath + "/reply" ).then().statusCode( 200 )
                .body( "sender.address", equalTo( "operator" ) ).body( "sender.provenance", equalTo( "OPERATOR" ) )
                .body( "recipient", equalTo( "orch-1" ) ).body( "threadId", equalTo( inbound.threadId() ) )
                .extract().path( "id" );
        write().body( reply ).post( inboundPath + "/reply" ).then().statusCode( 200 ).body( "id", equalTo( replyId ) );

        final String sentId = write().body( Map.of( "recipient", "*", "subject", "Notice", "body", "<b>Plain text</b>",
                        "requestId", UUID.randomUUID().toString() ) )
                .post( MESSAGES ).then().statusCode( 200 ).body( "body", equalTo( "<b>Plain text</b>" ) )
                .body( "sender.provenance", equalTo( "OPERATOR" ) ).extract().path( "id" );
        operator().queryParam( "folder", "inbox" ).get( MESSAGES ).then().statusCode( 200 )
                .body( "id", not( hasItem( sentId ) ) );
    }

    private static RequestSpecification operator()
    {
        return given().contentType( "application/json" ).header( "Authorization", OPERATE );
    }

    private static RequestSpecification write()
    {
        return operator().header( "X-Dashboard-Request", "1" );
    }
}
