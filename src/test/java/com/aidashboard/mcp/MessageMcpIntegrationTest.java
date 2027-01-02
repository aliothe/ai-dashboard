package com.aidashboard.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.assertSuccess;
import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.call;
import static com.aidashboard.mcp.McpCoordinatorIntegrationTest.initialize;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
final class MessageMcpIntegrationTest
{
    @Test
    void bindsMessagesToTheAuthenticatedMailboxAndIsolatesWorkflow() throws Exception
    {
        final var sender = initialize( "mcp-fixture-0123456789-abcdefghijk" );
        final var recipient = initialize( "coder-fixture-0123456789-abcdefghijk" );
        final var outsider = initialize( "reviewer-fixture-0123456789-abcdefghijk" );

        final JsonNode project = assertSuccess( sender, "create_project", Map.of(
                "name", "Messaging fixture", "orchestratorModelId", "claude-opus-4",
                "coderModelIds", List.of( "claude-sonnet-4" ),
                "reviewerModelIds", List.of( "gemini-2.5-pro" ) ) );
        final String projectId = project.path( "project" ).path( "id" ).asText();
        final String blueprintId = project.path( "defaultBlueprint" ).path( "id" ).asText();
        final String taskId = McpCoordinatorIntegrationTest.createTask( sender, blueprintId, "Message fixture task" );
        final Map<String, Object> blueprint = Map.of( "blueprintId", blueprintId );
        final JsonNode stateBefore = assertSuccess( sender, "get_blueprint", blueprint ).path( "tiers" );
        final JsonNode historyBefore = call( sender, "get_task_events", Map.of( "taskId", taskId ) );

        final Map<String, Object> arguments = Map.of(
                "recipient", "coder-1", "subject", "Review coordination", "body", "Please confirm receipt.",
                "requestId", UUID.randomUUID().toString(), "projectId", projectId, "blueprintId", blueprintId,
                "taskId", taskId );
        final JsonNode message = assertSuccess( sender, "send_message", arguments );
        final String id = message.path( "id" ).asText();
        final long sequence = message.path( "sequence" ).asLong();
        assertTrue( sequence > 0 );
        assertEquals( "orch-1", message.path( "sender" ).path( "address" ).asText() );
        assertEquals( "AUTHENTICATED", message.path( "sender" ).path( "provenance" ).asText() );
        assertEquals( id, assertSuccess( sender, "send_message", arguments ).path( "id" ).asText() );

        final var conflictingRetry = new HashMap<>( arguments );
        conflictingRetry.put( "body", "Different request body" );
        assertRejected( sender, "send_message", conflictingRetry );
        assertRejected( sender, "list_messages", Map.of( "address", "coder-1" ) );
        assertRejected( sender, "list_messages", Map.of( "folder", "all" ) );
        assertRejected( sender, "list_messages", Map.of( "limit", 101 ) );
        assertRejected( outsider, "acknowledge_message", Map.of( "messageId", id ) );
        assertRejected( outsider, "reply_message", Map.of(
                "messageId", id, "body", "Unsolicited reply", "requestId", UUID.randomUUID().toString() ) );

        final JsonNode outsiderInbox = assertSuccess( outsider, "list_messages", Map.of(
                "afterSequence", sequence - 1 ) ).path( "messages" );
        assertTrue( outsiderInbox.isArray() );
        assertTrue( outsiderInbox.isEmpty() );

        final var page = Map.<String, Object>of( "afterSequence", sequence - 1, "limit", 1 );
        final JsonNode inbox = assertSuccess( recipient, "list_messages", page ).path( "messages" );
        assertEquals( id, inbox.path( 0 ).path( "id" ).asText() );
        assertTrue( inbox.path( 0 ).path( "acknowledgedBy" ).isEmpty() );
        final Map<String, Object> receipt = Map.of( "messageId", id );
        final JsonNode acknowledged = assertSuccess( recipient, "acknowledge_message", receipt );
        assertEquals( "coder-1", acknowledged.path( "acknowledgedBy" ).path( 0 ).asText() );
        assertEquals( acknowledged, assertSuccess( recipient, "acknowledge_message", receipt ) );

        final JsonNode reply = assertSuccess( recipient, "reply_message", Map.of(
                "messageId", id, "body", "Confirmed", "requestId", UUID.randomUUID().toString() ) );
        assertEquals( id, reply.path( "parentId" ).asText() );
        assertEquals( message.path( "threadId" ), reply.path( "threadId" ) );
        assertEquals( "orch-1", reply.path( "recipient" ).asText() );
        assertEquals( taskId, reply.path( "taskId" ).asText() );
        assertEquals( stateBefore, assertSuccess( sender, "get_blueprint", blueprint ).path( "tiers" ) );
        assertEquals( historyBefore, call( sender, "get_task_events", Map.of( "taskId", taskId ) ) );
    }

    @Test
    void readOnlyPrincipalCannotWriteMessagesOrAcknowledgements() throws Exception
    {
        final var sender = initialize( "mcp-fixture-0123456789-abcdefghijk" );
        final var reader = initialize( "reader-fixture-0123456789-abcdefghijk" );
        final JsonNode message = assertSuccess( sender, "send_message", Map.of(
                "recipient", "read-only", "subject", "Read-only fixture", "body", "No response needed.",
                "requestId", UUID.randomUUID().toString() ) );
        final String id = message.path( "id" ).asText();
        final JsonNode inbox = assertSuccess( reader, "list_messages", Map.of(
                "afterSequence", message.path( "sequence" ).asLong() - 1 ) );
        assertEquals( id, inbox.path( "messages" ).path( 0 ).path( "id" ).asText() );
        assertRejected( reader, "acknowledge_message", Map.of( "messageId", id ) );
        assertRejected( reader, "reply_message", Map.of(
                "messageId", id, "body", "No", "requestId", UUID.randomUUID().toString() ) );
        assertRejected( reader, "send_message", Map.of(
                "recipient", "orch-1", "subject", "Forbidden", "body", "No",
                "requestId", UUID.randomUUID().toString() ) );
    }

    private static void assertRejected(
            final McpCoordinatorIntegrationTest.Session session, final String tool, final Map<String, Object> arguments )
            throws Exception
    {
        final JsonNode response = call( session, tool, arguments );
        assertTrue( response.path( "isError" ).asBoolean(), () -> tool + " unexpectedly returned " + response );
    }
}
