package com.aidashboard.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.persistence.BlueprintStore;
import se.acme.aidashboard.service.TaskWorkflowService;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class McpCoordinatorIntegrationTest
{
    private static final String COORDINATOR_TOKEN = "mcp-fixture-0123456789-abcdefghijk";
    private static final String CODER_TOKEN = "coder-fixture-0123456789-abcdefghijk";
    private static final String WORKER_ID = "delegated-coder";
    private static final String CODER_MODEL = "claude-sonnet-4";
    private static final BlueprintId GRANTED_BLUEPRINT = BlueprintId.parse( "597bab45-1f30-4c79-9aa4-dfeaae8ab124" );
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Inject
    BlueprintStore blueprintStore;

    @Inject
    TaskWorkflowService workflow;

    @Test
    void requiresAuthenticationAndBindsSessionsToThePrincipal() throws Exception
    {
        RestAssured.given().delete( "/mcp" ).then().statusCode( 401 );
        final Session coordinator = initialize( COORDINATOR_TOKEN );
        request( CODER_TOKEN ).header( "Mcp-Session-Id", coordinator.id() )
                .delete( "/mcp" ).then().statusCode( 403 );
        assertSuccess( coordinator, "list_projects", Map.of() );
    }

    @Test
    void delegatesCodingWithinTheGrantedBlueprintAndAuditsTheReporter() throws Exception
    {
        final Session coordinator = initialize( COORDINATOR_TOKEN );
        final Session coder = initialize( CODER_TOKEN );
        final Map<String, Object> projectArguments = Map.of(
                "name", "Coordinator integration test",
                "orchestratorModelId", "claude-opus-4",
                "coderModelIds", List.of( CODER_MODEL ),
                "reviewerModelIds", List.of( "gemini-2.5-pro" ) );
        assertDenied( coder, "create_project", projectArguments );

        final JsonNode project = assertSuccess( coordinator, "create_project", projectArguments );
        final ProjectId projectId = ProjectId.parse( project.path( "project" ).path( "id" ).asText() );
        final String sibling = project.path( "defaultBlueprint" ).path( "id" ).asText();
        final Instant now = Instant.now();
        if( blueprintStore.findById( GRANTED_BLUEPRINT ).isEmpty() )
        {
            blueprintStore.insert( new Blueprint(
                    GRANTED_BLUEPRINT, projectId, "Granted coordinator blueprint", "", BlueprintStatus.ACTIVE,
                    3, false, now, now ) );
        }

        final String siblingTask = createTask( coordinator, sibling, "Sibling task" );
        assertDenied( coordinator, "claim_next_task", workerClaim( sibling ) );
        assertDenied( coordinator, "start_task", workerTask( siblingTask ) );

        final String firstTask = createTask( coordinator, GRANTED_BLUEPRINT.toString(), "Claim task" );
        assertDenied( coder, "claim_next_task", workerClaim( GRANTED_BLUEPRINT.toString() ) );
        final JsonNode claimed = assertSuccess( coordinator, "claim_next_task", workerClaim( GRANTED_BLUEPRINT.toString() ) );
        assertTrue( claimed.path( "claimed" ).asBoolean() );
        assertEquals( firstTask, claimed.path( "task" ).path( "id" ).asText() );

        final String firstClaim = claimed.path( "claimId" ).asText();
        final Map<String, Object> progress = Map.of(
                "taskId", firstTask, "agentId", WORKER_ID, "modelId", CODER_MODEL, "claimId", firstClaim,
                "progressPercent", 50, "note", "Worker reports progress" );
        assertDenied( coder, "report_task_progress", progress );
        assertEquals( 50, assertSuccess( coordinator, "report_task_progress", progress ).path( "progressPercent" ).asInt() );
        submit( coordinator, firstTask, firstClaim );

        final String secondTask = createTask( coordinator, GRANTED_BLUEPRINT.toString(), "Start task" );
        final JsonNode started = assertSuccess( coordinator, "start_task", workerTask( secondTask ) );
        submit( coordinator, secondTask, started.path( "claimId" ).asText() );

        assertAudit( firstTask, "CLAIMED_FOR_CODING" );
        assertAudit( firstTask, "PROGRESS" );
        assertAudit( firstTask, "SUBMITTED_FOR_REVIEW" );
        assertAudit( secondTask, "STARTED" );
    }

    private void assertAudit( final String taskId, final String eventType ) throws Exception
    {
        final TaskEvent event = workflow.getTaskEvents( TaskId.parse( taskId ) ).stream()
                .filter( entry -> entry.eventType().equals( eventType ) )
                .findFirst()
                .orElseThrow();
        assertEquals( WORKER_ID, event.agentId() );
        assertEquals( "CODER", event.agentRole() );
        assertEquals( CODER_MODEL, event.modelId() );
        assertEquals( "orch-1", MAPPER.readTree( event.metadataJson() ).path( "reporterId" ).asText() );
    }

    static String createTask( final Session coordinator, final String blueprintId, final String title ) throws Exception
    {
        return assertSuccess( coordinator, "create_task", Map.of(
                "blueprintId", blueprintId, "agentId", "orch-1", "modelId", "claude-opus-4", "title", title,
                "priority", "P0" ) ).path( "task" ).path( "id" ).asText();
    }

    private static Map<String, Object> workerClaim( final String blueprintId )
    {
        return Map.of( "blueprintId", blueprintId, "agentId", WORKER_ID, "role", "CODER", "modelId", CODER_MODEL );
    }

    private static Map<String, Object> workerTask( final String taskId )
    {
        return Map.of( "taskId", taskId, "agentId", WORKER_ID, "modelId", CODER_MODEL );
    }

    private static void submit( final Session coordinator, final String taskId, final String claimId ) throws Exception
    {
        assertFalse( claimId.isBlank() );
        assertSuccess( coordinator, "submit_for_review", Map.of(
                "taskId", taskId, "agentId", WORKER_ID, "modelId", CODER_MODEL, "claimId", claimId ) );
    }

    private static void assertDenied( final Session session, final String name, final Map<String, Object> arguments )
            throws Exception
    {
        final JsonNode result = call( session, name, arguments );
        assertTrue( result.path( "isError" ).asBoolean(), () -> name + " unexpectedly returned " + result );
        assertTrue( result.path( "content" ).path( 0 ).path( "text" ).asText().contains( "not authorized" ) );
    }

    static JsonNode assertSuccess( final Session session, final String name, final Map<String, Object> arguments )
            throws Exception
    {
        final JsonNode result = call( session, name, arguments );
        assertFalse( result.path( "isError" ).asBoolean(), () -> name + " failed: " + result );
        return MAPPER.readTree( result.path( "content" ).path( 0 ).path( "text" ).asText() );
    }

    static JsonNode call( final Session session, final String name, final Map<String, Object> arguments ) throws Exception
    {
        final Response response = request( session.token() ).header( "Mcp-Session-Id", session.id() )
                .body( MAPPER.writeValueAsString( Map.of(
                        "jsonrpc", "2.0", "id", UUID.randomUUID().toString(), "method", "tools/call",
                        "params", Map.of( "name", name, "arguments", arguments ) ) ) )
                .post( "/mcp" ).then().statusCode( 200 ).extract().response();
        final String raw = response.asString().trim();
        if( raw.startsWith( "{" ) )
        {
            return MAPPER.readTree( raw ).path( "result" );
        }
        for( final String line : raw.split( "\\R" ) )
        {
            if( line.startsWith( "data:" ) )
            {
                return MAPPER.readTree( line.substring( "data:".length() ).trim() ).path( "result" );
            }
        }
        throw new AssertionError( "Unexpected MCP response body: " + raw );
    }

    static Session initialize( final String token ) throws Exception
    {
        final String sessionId = request( token )
                .body( MAPPER.writeValueAsString( Map.of(
                        "jsonrpc", "2.0", "id", "initialize", "method", "initialize",
                        "params", Map.of(
                                "protocolVersion", "2025-03-26", "capabilities", Map.of(),
                                "clientInfo", Map.of( "name", "coordinator-integration-test", "version", "1.0" ) ) ) ) )
                .post( "/mcp" ).then().statusCode( 200 ).extract().header( "Mcp-Session-Id" );
        assertNotNull( sessionId );
        request( token ).header( "Mcp-Session-Id", sessionId )
                .body( MAPPER.writeValueAsString( Map.of( "jsonrpc", "2.0", "method", "notifications/initialized" ) ) )
                .post( "/mcp" ).then().statusCode( 202 );
        return new Session( sessionId, token );
    }

    private static RequestSpecification request( final String token )
    {
        final RequestSpecification request = RestAssured.given()
                .contentType( "application/json" )
                .accept( "application/json, text/event-stream" );
        return token == null ? request : request.header( "Authorization", "Bearer " + token );
    }

    record Session( String id, String token )
    {
    }
}
