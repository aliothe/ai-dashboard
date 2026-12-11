package com.aidashboard.service

import com.aidashboard.domain.PendingToolApproval
import com.aidashboard.support.SqliteTestHarness
import spock.lang.Specification

import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class HarnessApprovalSpec extends Specification
{
    def "instant auto-approved tool calls never surface in UI while stalled calls emit pending and resolved SSE events"()
    {
        given:
        SqliteTestHarness.CapturingEventPublisher events = new SqliteTestHarness.CapturingEventPublisher()
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-11T21:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 50L )

        when: "a tool call completes immediately before the grace window"
        service.recordToolStart( "call-fast", "conv-1", "edit_file", "/repo/a.cpp", "/repo", "gemini-4-neon-high" )
        boolean clearedFast = service.recordToolEnd( "call-fast" )
        Thread.sleep( 80L )

        then: "no pending approval banner or SSE event is emitted"
        clearedFast
        service.listVisibleApprovals().isEmpty()
        events.published.isEmpty()

        when: "a file edit waits past the grace window for user approval"
        service.recordToolStart( "call-wait", "conv-1", "edit_file", "/repo/physics.cpp", "/repo", "gemini-4-neon-high" )
        Thread.sleep( 100L )
        List<PendingToolApproval> visible = service.listVisibleApprovals()

        then: "the approval surfaces in the UI list and publishes harness.approval_pending"
        visible.size() == 1
        visible[ 0 ].toolCallId() == "call-wait"
        visible[ 0 ].target() == "/repo/physics.cpp"
        events.published.any { it.type() == "harness.approval_pending" }

        when: "the user approves the edit and PostToolUse fires"
        events.clear()
        service.recordToolEnd( "call-wait" )

        then: "the pending entry clears and publishes harness.approval_resolved"
        service.listVisibleApprovals().isEmpty()
        events.published.any { it.type() == "harness.approval_resolved" }

        cleanup:
        service.shutdown()
    }

    def "clearConversation removes all pending approvals when a conversation stops"()
    {
        given:
        SqliteTestHarness.CapturingEventPublisher events = new SqliteTestHarness.CapturingEventPublisher()
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-11T21:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 0L )

        when:
        service.recordToolStart( "call-1", "conv-a", "edit_file", "/repo/a.cpp", "/repo", "gemini-4-neon-high" )
        service.recordToolStart( "call-2", "conv-b", "write_file", "/repo/b.cpp", "/repo", "gemini-4-neon-high" )
        int cleared = service.clearConversation( "conv-a" )

        then:
        cleared == 1
        service.listVisibleApprovals()*.toolCallId() == [ "call-2" ]

        cleanup:
        service.shutdown()
    }
}
