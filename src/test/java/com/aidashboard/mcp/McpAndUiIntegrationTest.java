package com.aidashboard.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end Quarkus integration test exercising the Streamable HTTP MCP server ({@code /mcp}) and minimal UI API
 * ({@code /ui/api}) backed by embedded SQLite and Narayana JTA.
 */
@QuarkusTest
class McpAndUiIntegrationTest
{
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void servesDarkModeWebComponentsDashboard()
    {
        final String html = operatorRequest()
                .get( "/" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString();
        assertTrue( html.contains( "data-theme=\"dark\"" ) );
        assertTrue( html.contains( "<dashboard-app></dashboard-app>" ) );

        operatorRequest()
                .get( "/styles/tokens.css" )
                .then()
                .statusCode( 200 );
        operatorRequest()
                .get( "/js/main.js" )
                .then()
                .statusCode( 200 );
    }

    @Test
    void discoversToolsAndReadsCatalogAcrossIndependentSessions() throws Exception
    {
        final TestSession sessionId = initializeMcpSession();
        final JsonNode toolsList = callMcp( sessionId, "2", "tools/list", Map.of() );
        final List<String> toolNames = new java.util.ArrayList<>();
        for( final JsonNode tool : toolsList.path( "result" ).path( "tools" ) )
        {
            assertEquals( "object", tool.path( "inputSchema" ).path( "type" ).asText() );
            toolNames.add( tool.path( "name" ).asText() );
        }
        assertTrue( toolNames.containsAll( List.of(
                "list_models", "sync_available_models", "list_projects", "create_project", "get_team_config", "get_model_telemetry",
                "list_blueprints", "create_blueprint", "update_blueprint", "get_blueprint",
                "create_task", "update_task", "claim_next_task", "submit_for_review", "approve_task", "request_changes",
                "block_task", "request_user_input", "start_task", "report_task_progress", "cancel_task", "get_task_events" ) ) );

        final List<JsonNode> models = callToolJsonList( sessionId, "3", "list_models", Map.of() );
        assertFalse( models.isEmpty() );

        final TestSession secondSession = initializeMcpSession();
        assertFalse( sessionId.id().equals( secondSession.id() ) );
        assertEquals( models, callToolJsonList( secondSession, "4", "list_models", Map.of() ) );
        callToolJsonList( secondSession, "5", "list_projects", Map.of() );
    }

    @Test
    void legacyReplacementOnlyDisablesMissingModelsWithinTheRequestedSource() throws Exception
    {
        final TestSession session = initializeMcpSession();
        final String source = java.util.UUID.randomUUID().toString();
        final String nativeId = "shared-" + source;
        final Map<String, String> shared = Map.of( "id", nativeId, "provider", "Shared vendor" );
        final Map<String, String> stale = Map.of( "id", "stale-" + source, "provider", "Shared vendor" );
        callToolJson( session, "codex-sync", "sync_available_models", Map.of(
                "harnessName", "Codex", "sourceId", source, "models", List.of( shared ) ) );
        callToolJson( session, "agy-sync", "sync_available_models", Map.of(
                "harnessName", "Antigravity", "sourceId", source, "models", List.of( shared, stale ) ) );
        final JsonNode refreshed = callToolJson( session, "agy-refresh", "sync_available_models", Map.of(
                "harnessName", "Antigravity", "sourceId", source, "models", List.of( shared ),
                "replaceCatalog", true ) );
        assertEquals( 1, refreshed.path( "disabledCount" ).asInt() );
        final List<JsonNode> models = callToolJsonList( session, "list-after-sync", "list_models", Map.of() );
        assertEquals( 2, models.stream().filter( model -> nativeId.equals( model.path( "nativeId" ).asText() ) ).count() );
        assertTrue( models.stream().anyMatch( model -> "claude-sonnet-4".equals( model.path( "id" ).asText() ) ) );
    }

    @Test
    void rejectsImmediateActivationOnBothCreationTools() throws Exception
    {
        final TestSession session = initializeMcpSession();
        final Map<String, Object> project = Map.of(
                "name", "Draft creation",
                "orchestratorModelId", "claude-opus-4",
                "coderModelIds", List.of( "claude-sonnet-4" ),
                "reviewerModelIds", List.of( "gemini-2.5-pro" ) );
        final List<JsonNode> before = callToolJsonList( session, "2", "list_projects", Map.of() );
        final Map<String, Object> immediate = new java.util.HashMap<>( project );
        immediate.put( "startImmediately", true );
        final JsonNode denied = callMcp( session, "3", "tools/call", Map.of(
                "name", "create_project", "arguments", immediate ) );
        assertTrue( denied.path( "result" ).path( "isError" ).asBoolean() );
        assertEquals( before, callToolJsonList( session, "4", "list_projects", Map.of() ) );

        immediate.put( "startImmediately", false );
        final JsonNode created = callToolJson( session, "5", "create_project", immediate );
        assertEquals( "DRAFT", created.path( "defaultBlueprint" ).path( "status" ).asText() );
        final String projectId = created.path( "project" ).path( "id" ).asText();
        final JsonNode rejected = callMcp( session, "6", "tools/call", Map.of(
                "name", "create_blueprint", "arguments", Map.of(
                        "projectId", projectId, "title", "Immediate", "startImmediately", true ) ) );
        assertTrue( rejected.path( "result" ).path( "isError" ).asBoolean() );
        assertEquals( 1, callToolJsonList( session, "7", "list_blueprints", Map.of( "projectId", projectId ) ).size() );
    }

    @Test
    void mcpWorkflowEnforcesTeamRolesAndPriorityGateAndSyncsWithUiApi() throws Exception
    {
        final TestSession sessionId = initializeMcpSession();
        // 1a. Harness syncs its available models over MCP and they immediately appear in UI catalog
        final String syncedModelId = "agy-pro-" + java.util.UUID.randomUUID();
        final JsonNode syncResult = callToolJson( sessionId, "2b", "sync_available_models", Map.of(
                "harnessName", "Antigravity",
                "models", List.of(
                        Map.of( "id", syncedModelId, "displayName", "Antigravity Pro Test", "provider", "Antigravity" ) ) ) );
        assertEquals( 1, syncResult.path( "insertedCount" ).asInt() );
        final String uiModelsJson = operatorRequest()
                .get( "/ui/api/models" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString();
        assertTrue( uiModelsJson.contains( syncedModelId ) );

        // 1b. Malformed non-UUID IDs are rejected cleanly at both MCP and UI boundaries
        final JsonNode invalidUuidMcp = callMcp( sessionId, "2c", "tools/call", Map.of(
                "name", "get_blueprint",
                "arguments", Map.of( "blueprintId", "not-a-valid-uuid" ) ) );
        assertTrue( invalidUuidMcp.path( "result" ).path( "isError" ).asBoolean() );
        operatorRequest()
                .get( "/ui/api/blueprints/not-a-valid-uuid" )
                .then()
                .statusCode( 400 );

        // 2. Create project + default 3-level blueprint via MCP
        final JsonNode createdProject = callToolJson( sessionId, "3", "create_project", Map.of(
                "name", "MCP Integration Project",
                "description", "End-to-end MCP verification",
                "orchestratorModelId", "claude-opus-4",
                "coderModelIds", List.of( "claude-sonnet-4" ),
                "reviewerModelIds", List.of( "gemini-2.5-pro" ) ) );
        final String blueprintId = createdProject.path( "defaultBlueprint" ).path( "id" ).asText();
        assertEquals( 3, createdProject.path( "defaultBlueprint" ).path( "priorityLevels" ).asInt() );
        assertEquals( "DRAFT", createdProject.path( "defaultBlueprint" ).path( "status" ).asText() );

        // 3. Verify get_team_config returns configured Orchestrator, Coders, Reviewers
        final JsonNode teamConfig = callToolJson( sessionId, "4", "get_team_config", Map.of( "blueprintId", blueprintId ) );
        assertEquals( "claude-opus-4", teamConfig.path( "orchestratorModelId" ).asText() );
        assertEquals( "claude-sonnet-4", teamConfig.path( "coderModelIds" ).get( 0 ).asText() );
        assertEquals( "gemini-2.5-pro", teamConfig.path( "reviewerModelIds" ).get( 0 ).asText() );

        // 4. Create one P0 task and one P1 task
        final JsonNode p0Task = callToolJson( sessionId, "5", "create_task", Map.of(
                "blueprintId", blueprintId,
                "agentId", "orch-1",
                "modelId", "claude-opus-4",
                "title", "P0 Core Task",
                "priority", "P0" ) ).path( "task" );
        final JsonNode p1Task = callToolJson( sessionId, "6", "create_task", Map.of(
                "blueprintId", blueprintId,
                "agentId", "orch-1",
                "modelId", "claude-opus-4",
                "title", "P1 Follow-up Task",
                "priority", "P1" ) ).path( "task" );
        final String p0Id = p0Task.path( "id" ).asText();
        final String p1Id = p1Task.path( "id" ).asText();

        final TestSession coder = initializeMcpSession( "coder-fixture-0123456789-abcdefghijk" );
        final TestSession reviewer = initializeMcpSession( "reviewer-fixture-0123456789-abcdefghijk" );

        // 4b. Coder cannot claim while blueprint is still DRAFT; human approves blueprint via UI API
        final JsonNode draftClaim = callMcp( coder, "6b", "tools/call", Map.of(
                "name", "claim_next_task",
                "arguments", Map.of(
                        "blueprintId", blueprintId,
                        "agentId", "coder-1",
                        "role", "CODER",
                        "modelId", "claude-sonnet-4" ) ) );
        assertTrue( draftClaim.path( "result" ).path( "isError" ).asBoolean() );

        operatorRequest()
                .post( "/ui/api/blueprints/" + blueprintId + "/approve" )
                .then()
                .statusCode( 200 );

        // 5. Unauthorized model attempting to claim as CODER returns MCP isError=true
        final JsonNode unauthorizedClaim = callMcp( coder, "7", "tools/call", Map.of(
                "name", "claim_next_task",
                "arguments", Map.of(
                        "blueprintId", blueprintId,
                        "agentId", "bad-coder",
                        "role", "CODER",
                        "modelId", "gpt-5" ) ) );
        assertTrue( unauthorizedClaim.path( "result" ).path( "isError" ).asBoolean() );

        // 6. Attempting to start P1 while P0 is open fails with priority gate error
        final JsonNode blockedStart = callMcp( coder, "8", "tools/call", Map.of(
                "name", "start_task",
                "arguments", Map.of(
                        "taskId", p1Id,
                        "agentId", "coder-1",
                        "modelId", "claude-sonnet-4" ) ) );
        assertTrue( blockedStart.path( "result" ).path( "isError" ).asBoolean() );

        // 7. Authorized coder claims P0, reports progress, and submits for review
        final JsonNode claimed = callToolJson( coder, "9", "claim_next_task", Map.of(
                "blueprintId", blueprintId,
                "agentId", "coder-1",
                "role", "CODER",
                "modelId", "claude-sonnet-4" ) );
        assertTrue( claimed.path( "claimed" ).asBoolean() );
        assertEquals( p0Id, claimed.path( "task" ).path( "id" ).asText() );

        final String coderClaimId = claimed.path( "claimId" ).asText();
        assertFalse( coderClaimId.isBlank() );
        assertFalse( claimed.path( "task" ).has( "claimId" ) );

        callToolJson( coder, "10", "report_task_progress", Map.of(
                "taskId", p0Id,
                "agentId", "coder-1",
                "modelId", "claude-sonnet-4",
                "claimId", coderClaimId,
                "progressPercent", 75,
                "note", "Implemented core logic" ) );
        callToolJson( coder, "11", "submit_for_review", Map.of(
                "taskId", p0Id,
                "agentId", "coder-1",
                "modelId", "claude-sonnet-4",
                "claimId", coderClaimId,
                "summaryNote", "Ready for review",
                "branchOrCommit", "feat/core-p0",
                "changedFiles", List.of( "src/Main.java" ),
                "testCommand", "./gradlew test",
                "testSummary", "28 passed, 0 failed" ) );

        // 8. Verify UI API shows P0 in IN_REVIEW with structured evidence and P1 still locked
        final Response uiSnapshotBefore = operatorRequest()
                .get( "/ui/api/blueprints/" + blueprintId )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final JsonNode snapBefore = MAPPER.readTree( uiSnapshotBefore.asString() );
        assertEquals( "P0", snapBefore.path( "activePriorityTier" ).asText() );
        assertTrue( snapBefore.path( "tiers" ).get( 1 ).path( "locked" ).asBoolean() );
        assertEquals( "feat/core-p0", snapBefore.path( "tiers" ).get( 0 ).path( "tasks" ).get( 0 )
                .path( "evidence" ).path( "branchOrCommit" ).asText() );

        final JsonNode unclaimedReview = callMcp( reviewer, "11b", "tools/call", Map.of(
                "name", "approve_task",
                "arguments", Map.of( "taskId", p0Id, "agentId", "rev-1", "modelId", "gemini-2.5-pro",
                        "claimId", coderClaimId ) ) );
        assertTrue( unclaimedReview.path( "result" ).path( "isError" ).asBoolean() );

        // 9. Authorized reviewer claims review and approves P0 -> unlocks P1
        final JsonNode reviewClaim = callToolJson( reviewer, "12", "claim_next_task", Map.of(
                "blueprintId", blueprintId,
                "agentId", "rev-1",
                "role", "REVIEWER",
                "modelId", "gemini-2.5-pro" ) );
        assertEquals( p0Id, reviewClaim.path( "task" ).path( "id" ).asText() );

        final JsonNode approval = callToolJson( reviewer, "13", "approve_task", Map.of(
                "taskId", p0Id,
                "agentId", "rev-1",
                "modelId", "gemini-2.5-pro",
                "claimId", reviewClaim.path( "claimId" ).asText(),
                "reviewNote", "Approved" ) );
        assertEquals( "P1", approval.path( "unlockedPriorityTier" ).asText() );

        // 10. Verify UI API now shows P1 unlocked and active, and model telemetry records coder + reviewer stats
        final Response uiSnapshotAfter = operatorRequest()
                .get( "/ui/api/blueprints/" + blueprintId )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final JsonNode snapAfter = MAPPER.readTree( uiSnapshotAfter.asString() );
        assertEquals( "P1", snapAfter.path( "activePriorityTier" ).asText() );
        assertFalse( snapAfter.path( "tiers" ).get( 1 ).path( "locked" ).asBoolean() );

        final String projectId = createdProject.path( "project" ).path( "id" ).asText();
        final JsonNode telemetry = callToolJson( sessionId, "14", "get_model_telemetry", Map.of( "projectId", projectId ) );
        assertEquals( projectId, telemetry.path( "projectId" ).asText() );
        assertTrue( telemetry.path( "models" ).isArray() && telemetry.path( "models" ).size() >= 2 );
        final Response uiTelemetryResp = operatorRequest()
                .get( "/ui/api/projects/" + projectId + "/telemetry" )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final JsonNode uiTelemetry = MAPPER.readTree( uiTelemetryResp.asString() );
        assertTrue( uiTelemetry.isArray() && uiTelemetry.size() >= 2 );

        // 10b. Multi-blueprint workflow: create second blueprint via MCP, update via MCP, inspect summaries,
        // per-blueprint team/telemetry/activity, and default/complete/archive/unarchive lifecycle via UI API
        final JsonNode secondBlueprint = callToolJson( sessionId, "14b", "create_blueprint", Map.of(
                "projectId", projectId,
                "title", "Editor Blueprint",
                "summaryMarkdown", "Visual editor workstream",
                "priorityLevels", 4,
                "reviewerOverrides", List.of( "gpt-5" ) ) );
        final String secondBlueprintId = secondBlueprint.path( "id" ).asText();
        assertEquals( "DRAFT", secondBlueprint.path( "status" ).asText() );

        final JsonNode updatedSecond = callToolJson( sessionId, "14c", "update_blueprint", Map.of(
                "blueprintId", secondBlueprintId,
                "agentId", "orch-1",
                "modelId", "claude-opus-4",
                "title", "Editor Blueprint v2",
                "priorityLevels", 5 ) );
        assertEquals( "Editor Blueprint v2", updatedSecond.path( "title" ).asText() );
        assertEquals( 5, updatedSecond.path( "priorityLevels" ).asInt() );
        assertEquals( "DRAFT", updatedSecond.path( "status" ).asText() );

        callToolJson( sessionId, "14d", "create_task", Map.of(
                "blueprintId", secondBlueprintId,
                "agentId", "orch-1",
                "modelId", "claude-opus-4",
                "title", "Editor P0 Task",
                "priority", "P0" ) );

        final List<JsonNode> mcpBlueprints = callToolJsonList( sessionId, "14e", "list_blueprints", Map.of( "projectId", projectId ) );
        assertEquals( 2, mcpBlueprints.size() );
        assertEquals( "P0", mcpBlueprints.get( 1 ).path( "activePriorityTier" ).asText() );
        assertTrue( mcpBlueprints.get( 1 ).path( "blueprintOverrideApplied" ).asBoolean() );

        final JsonNode bpTelemetryMcp = callToolJson( sessionId, "14f", "get_model_telemetry", Map.of(
                "blueprintId", blueprintId ) );
        assertEquals( projectId, bpTelemetryMcp.path( "projectId" ).asText() );
        assertEquals( blueprintId, bpTelemetryMcp.path( "blueprintId" ).asText() );
        assertTrue( bpTelemetryMcp.path( "models" ).size() >= 2 );

        // Verify /ui/api/projects includes embedded blueprints and computes P0 across non-archived blueprints
        final JsonNode uiProjects = MAPPER.readTree( operatorRequest()
                .get( "/ui/api/projects" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        JsonNode matchedProject = null;
        for( final JsonNode entry : uiProjects )
        {
            if( projectId.equals( entry.path( "project" ).path( "id" ).asText() ) )
            {
                matchedProject = entry;
                break;
            }
        }
        assertNotNull( matchedProject );
        assertEquals( 2, matchedProject.path( "blueprintCount" ).asInt() );
        assertEquals( 2, matchedProject.path( "blueprints" ).size() );
        assertEquals( "P0", matchedProject.path( "activePriorityTier" ).asText() );

        // Verify /blueprint-summaries, /team, /telemetry, /activity?blueprintId=..., /default, /complete, /archive, /unarchive
        final JsonNode uiBpSummaries = MAPPER.readTree( operatorRequest()
                .get( "/ui/api/projects/" + projectId + "/blueprint-summaries" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertEquals( 2, uiBpSummaries.size() );

        final JsonNode uiBpTeam = MAPPER.readTree( operatorRequest()
                .get( "/ui/api/blueprints/" + secondBlueprintId + "/team" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertEquals( "gpt-5", uiBpTeam.path( "reviewerOverrides" ).get( 0 ).asText() );
        assertTrue( uiBpTeam.path( "coderOverrides" ).isEmpty() );
        assertEquals( "gemini-2.5-pro", uiBpTeam.path( "projectTeam" ).path( "reviewerModelIds" ).get( 0 ).asText() );

        final JsonNode uiBpTelemetry = MAPPER.readTree( operatorRequest()
                .get( "/ui/api/blueprints/" + blueprintId + "/telemetry" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertTrue( uiBpTelemetry.isArray() && uiBpTelemetry.size() >= 2 );

        final JsonNode uiBpActivity = MAPPER.readTree( operatorRequest()
                .get( "/ui/api/activity?limit=20&blueprintId=" + secondBlueprintId )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertEquals( 1, uiBpActivity.size() );

        final JsonNode newDefaultResp = MAPPER.readTree( operatorRequest()
                .post( "/ui/api/blueprints/" + secondBlueprintId + "/default" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertTrue( newDefaultResp.path( "defaultBlueprint" ).asBoolean() );

        final JsonNode completedBp = MAPPER.readTree( operatorRequest()
                .post( "/ui/api/blueprints/" + blueprintId + "/complete" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertEquals( "COMPLETED", completedBp.path( "status" ).asText() );

        operatorRequest()
                .post( "/ui/api/blueprints/" + secondBlueprintId + "/archive" )
                .then()
                .statusCode( 200 );
        final JsonNode unarchivedBp = MAPPER.readTree( operatorRequest()
                .post( "/ui/api/blueprints/" + secondBlueprintId + "/unarchive" )
                .then()
                .statusCode( 200 )
                .extract()
                .asString() );
        assertEquals( "DRAFT", unarchivedBp.path( "status" ).asText() );

        // 11. Verify harness approval hook endpoints, CSRF guard, and instant ASK fallback when no SSE browser is connected
        final Response settingsResp = operatorRequest()
                .get( "/ui/api/harness/approvals/settings" )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final String csrfToken = MAPPER.readTree( settingsResp.asString() ).path( "csrfToken" ).asText();
        assertFalse( csrfToken.isBlank() );

        // Decision endpoint rejects missing/invalid CSRF token with 403
        operatorRequest()
                .contentType( "application/json" )
                .body( MAPPER.writeValueAsString( Map.of( "decision", "ALLOW" ) ) )
                .post( "/ui/api/harness/approvals/tool-missing-token/decide" )
                .then()
                .statusCode( 403 );

        // Wait endpoint falls back immediately to 'ask' when no browser SSE subscriber is connected
        final String toolCallId = "tool-" + java.util.UUID.randomUUID();
        final Response waitResp = RestAssured.given()
                .header( "Authorization", "Bearer hook-fixture-0123456789-abcdefghijk" )
                .contentType( "application/json" )
                .body( MAPPER.writeValueAsString( Map.of(
                        "toolCallId", toolCallId,
                        "conversationId", "conv-test",
                        "toolName", "replace_file_content",
                        "target", "/repo/src/main.cpp",
                        "workspacePath", "/repo",
                        "modelName", "gemini-4-neon-high",
                        "waitSeconds", 5 ) ) )
                .post( "/ui/api/harness/approvals/wait" )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        assertEquals( "ask", MAPPER.readTree( waitResp.asString() ).path( "decision" ).asText() );

        // Dismiss succeeds with valid CSRF token
        operatorRequest()
                .header( "X-Dashboard-Token", csrfToken )
                .delete( "/ui/api/harness/approvals/" + toolCallId )
                .then()
                .statusCode( 200 );
    }

    private record TestSession( String id, String token )
    {
    }

    private static RequestSpecification operatorRequest()
    {
        return RestAssured.given()
                .auth().preemptive().basic( "operator", "operator-fixture-0123456789-abcdefghijk" )
                .header( "X-Dashboard-Request", "1" );
    }

    private TestSession initializeMcpSession() throws Exception
    {
        return initializeMcpSession( "mcp-fixture-0123456789-abcdefghijk" );
    }

    private TestSession initializeMcpSession( final String token ) throws Exception
    {
        final Map<String, Object> payload = Map.of(
                "jsonrpc", "2.0",
                "id", "1",
                "method", "initialize",
                "params", Map.of(
                        "protocolVersion", "2025-03-26",
                        "capabilities", Map.of(),
                        "clientInfo", Map.of( "name", "integration-test", "version", "1.0" ) ) );
        final Response response = RestAssured.given()
                .header( "Authorization", "Bearer " + token )
                .contentType( "application/json" )
                .accept( "application/json, text/event-stream" )
                .body( MAPPER.writeValueAsString( payload ) )
                .post( "/mcp" )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final String sessionId = response.getHeader( "Mcp-Session-Id" );
        assertNotNull( sessionId, "MCP session ID header must be returned on initialize" );
        assertFalse( sessionId.isBlank() );
        RestAssured.given()
                .header( "Authorization", "Bearer " + token )
                .contentType( "application/json" )
                .accept( "application/json, text/event-stream" )
                .header( "Mcp-Session-Id", sessionId )
                .body( MAPPER.writeValueAsString( Map.of(
                        "jsonrpc", "2.0", "method", "notifications/initialized" ) ) )
                .post( "/mcp" )
                .then()
                .statusCode( 202 );
        return new TestSession( sessionId, token );
    }

    private JsonNode callToolJson(
            final TestSession sessionId,
            final String requestId,
            final String toolName,
            final Map<String, Object> arguments ) throws Exception
    {
        final JsonNode response = callMcp( sessionId, requestId, "tools/call", Map.of(
                "name", toolName,
                "arguments", arguments ) );
        assertFalse( response.path( "result" ).path( "isError" ).asBoolean(),
                "Expected successful tool call for " + toolName + ", got: " + response );
        final String text = response.path( "result" ).path( "content" ).get( 0 ).path( "text" ).asText();
        return MAPPER.readTree( text );
    }

    private List<JsonNode> callToolJsonList(
            final TestSession sessionId,
            final String requestId,
            final String toolName,
            final Map<String, Object> arguments ) throws Exception
    {
        final JsonNode response = callMcp( sessionId, requestId, "tools/call", Map.of(
                "name", toolName,
                "arguments", arguments ) );
        assertFalse( response.path( "result" ).path( "isError" ).asBoolean(),
                "Expected successful tool call for " + toolName + ", got: " + response );
        final JsonNode content = response.path( "result" ).path( "content" );
        final List<JsonNode> items = new java.util.ArrayList<>();
        if( content.size() == 1 )
        {
            final JsonNode parsed = MAPPER.readTree( content.get( 0 ).path( "text" ).asText() );
            if( parsed.isArray() )
            {
                for( final JsonNode element : parsed )
                {
                    items.add( element );
                }
                return items;
            }
            items.add( parsed );
            return items;
        }
        for( final JsonNode entry : content )
        {
            items.add( MAPPER.readTree( entry.path( "text" ).asText() ) );
        }
        return items;
    }

    private JsonNode callMcp(
            final TestSession sessionId,
            final String requestId,
            final String method,
            final Map<String, Object> params ) throws Exception
    {
        final Map<String, Object> payload = Map.of(
                "jsonrpc", "2.0",
                "id", requestId,
                "method", method,
                "params", params );
        final Response response = RestAssured.given()
                .header( "Authorization", "Bearer " + sessionId.token() )
                .contentType( "application/json" )
                .accept( "application/json, text/event-stream" )
                .header( "Mcp-Session-Id", sessionId.id() )
                .body( MAPPER.writeValueAsString( payload ) )
                .post( "/mcp" )
                .then()
                .statusCode( 200 )
                .extract()
                .response();
        final String raw = response.asString().trim();
        if( raw.startsWith( "{" ) )
        {
            return MAPPER.readTree( raw );
        }
        // Handle SSE-wrapped JSON-RPC response if Streamable HTTP replies as text/event-stream
        for( final String line : raw.split( "\\R" ) )
        {
            if( line.startsWith( "data:" ) )
            {
                final String json = line.substring( "data:".length() ).trim();
                if( json.startsWith( "{" ) )
                {
                    return MAPPER.readTree( json );
                }
            }
        }
        throw new AssertionError( "Unexpected MCP response body: " + raw );
    }
}
