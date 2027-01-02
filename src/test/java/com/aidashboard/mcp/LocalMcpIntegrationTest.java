package com.aidashboard.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.QuarkusTestProfile;
import io.quarkus.test.junit.TestProfile;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.persistence.BlueprintStore;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.assertSuccess;
import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.call;
import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.createTask;
import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.initialize;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestProfile( LocalMcpIntegrationTest.LocalProfile.class )
final class LocalMcpIntegrationTest
{
    public static final class LocalProfile implements QuarkusTestProfile
    {
        @Override
        public Map<String, String> getConfigOverrides()
        {
            return Map.of( "dashboard.mcp.credentials", "" );
        }
    }

    @Inject
    BlueprintStore blueprints;

    @Test
    void rejectsBrowserRequestsAndUnexpectedCredentials()
    {
        given().header( "Origin", "https://other.test" ).post( "/mcp" ).then().statusCode( 403 );
        given().header( "Sec-Fetch-Site", "same-origin" ).post( "/mcp" ).then().statusCode( 403 );
        given().header( "Authorization", "Bearer unexpected" ).post( "/mcp" ).then().statusCode( 401 );
    }

    @Test
    void labelsLocalMailboxesAsUnverified() throws Exception
    {
        final var sender = initialize( null );
        final var recipient = initialize( null );
        final String destination = "agy/lifecycle-" + UUID.randomUUID();
        final Map<String, Object> args = Map.of( "recipient", destination, "subject", "Lifecycle verification",
                "body", "Please check the disposable fixture.", "requestId", UUID.randomUUID().toString() );
        assertTrue( call( sender, "send_message", args ).path( "isError" ).asBoolean() );
        final var operator = new HashMap<>( args );
        operator.put( "address", "operator" );
        assertTrue( call( sender, "send_message", operator ).path( "isError" ).asBoolean() );

        final var direct = new HashMap<>( args );
        direct.put( "address", "codex" );
        direct.put( "sessionLabel", "fixture-one" );
        final JsonNode message = assertSuccess( sender, "send_message", direct );
        assertEquals( "codex", message.path( "sender" ).path( "address" ).asText() );
        assertEquals( "LOCAL_UNVERIFIED", message.path( "sender" ).path( "provenance" ).asText() );
        assertEquals( "fixture-one", message.path( "sender" ).path( "sessionId" ).asText() );
        final JsonNode inbox = assertSuccess( recipient, "list_messages", Map.of(
                "address", destination, "afterSequence", message.path( "sequence" ).asLong() - 1 ) );
        assertEquals( message.path( "id" ), inbox.path( "messages" ).path( 0 ).path( "id" ) );
    }

    @Test
    void localSessionsUseTeamAndClaimChecks() throws Exception
    {
        final var planner = initialize( null );
        final var worker = initialize( null );
        final String model = "claude-sonnet-4";
        final JsonNode project = assertSuccess( planner, "create_project", Map.of(
                "name", "Local MCP test", "orchestratorModelId", "claude-opus-4",
                "coderModelIds", List.of( model ), "reviewerModelIds", List.of( "gemini-2.5-pro" ) ) );
        final ProjectId projectId = ProjectId.parse( project.path( "project" ).path( "id" ).asText() );
        final BlueprintId scope = BlueprintId.parse( UUID.randomUUID().toString() );
        final Instant now = Instant.now();
        blueprints.insert( new Blueprint( scope, projectId, "Local", "", BlueprintStatus.ACTIVE, 3, false, now, now ) );
        final String id = createTask( planner, scope.toString(), "Local task" );
        assertTrue( call( worker, "start_task", Map.of( "taskId", id, "agentId", "worker",
                "modelId", "gemini-2.5-pro" ) ).path( "isError" ).asBoolean() );
        final JsonNode started = assertSuccess( worker, "start_task", Map.of(
                "taskId", id, "agentId", "worker", "modelId", model ) );
        assertTrue( call( worker, "report_task_progress", Map.of( "taskId", id, "agentId", "worker",
                "modelId", model, "claimId", UUID.randomUUID().toString(), "progressPercent", 25, "note", "Coding" ) )
                .path( "isError" ).asBoolean() );
        assertSuccess( worker, "report_task_progress", Map.of( "taskId", id, "agentId", "worker",
                "modelId", model, "claimId", started.path( "claimId" ).asText(), "progressPercent", 25, "note", "Coding" ) );
    }
}
