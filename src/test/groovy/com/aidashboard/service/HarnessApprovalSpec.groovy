package com.aidashboard.service

import se.acme.aidashboard.domain.ApprovalResolution
import se.acme.aidashboard.domain.DashboardEvent
import se.acme.aidashboard.domain.HarnessApprovalDecision
import se.acme.aidashboard.domain.PendingToolApproval
import io.smallrye.mutiny.Multi
import io.smallrye.mutiny.Uni
import se.acme.aidashboard.service.DashboardEventPublisher
import se.acme.aidashboard.service.HarnessApprovalService
import spock.lang.Specification

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

class HarnessApprovalSpec extends Specification
{
    def setupSpec()
    {
        // Initialize MicroProfile ContextManagerProvider once on a single thread outside Quarkus bootstrap.
        Uni.createFrom().item( 0 ).onItem().invoke( { _ -> } as Consumer<Integer> ).await().indefinitely()
    }
    static final class StubPublisher implements DashboardEventPublisher
    {
        final List<DashboardEvent> published = new CopyOnWriteArrayList<>()
        volatile int subscribers

        StubPublisher( final int subscribers = 0 )
        {
            this.subscribers = subscribers
        }

        @Override
        void publish( final DashboardEvent event )
        {
            published.add( event )
        }

        @Override
        Multi<DashboardEvent> stream()
        {
            return Multi.createFrom().empty()
        }

        @Override
        int activeSubscriberCount()
        {
            return subscribers
        }
    }

    def "instant auto-approved tool calls never surface in UI while stalled passive calls emit pending and resolved SSE events"()
    {
        given:
        StubPublisher events = new StubPublisher( 1 )
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-11T21:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 50L )

        when: "a tool call completes immediately before the grace window"
        service.recordToolStart( "call-fast", "conv-1", "replace_file_content", "/repo/a.cpp", "/repo", "gemini-4-neon-high" )
        boolean clearedFast = service.recordToolEnd( "call-fast" )
        Thread.sleep( 80L )

        then:
        clearedFast
        service.listVisibleApprovals().isEmpty()
        events.published.isEmpty()

        when: "a file edit waits past the grace window for user approval"
        service.recordToolStart( "call-wait", "conv-1", "replace_file_content", "/repo/physics.cpp", "/repo", "gemini-4-neon-high" )
        Thread.sleep( 100L )
        List<PendingToolApproval> visible = service.listVisibleApprovals()

        then:
        visible.size() == 1
        visible[ 0 ].toolCallId() == "call-wait"
        !visible[ 0 ].interactive()
        events.published.any { it.type() == "harness.approval_pending" }

        when: "PostToolUse clears the call"
        events.published.clear()
        service.recordToolEnd( "call-wait" )

        then:
        service.listVisibleApprovals().isEmpty()
        events.published.any { it.type() == "harness.approval_resolved" }

        cleanup:
        service.shutdown()
    }

    def "interactive wait falls back immediately to ASK when no browser is connected"()
    {
        given:
        StubPublisher events = new StubPublisher( 0 )
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-12T12:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 50L )

        when:
        ApprovalResolution res = service.waitForDecision(
                "call-no-ui", "conv-1", "replace_file_content", "/repo/a.cpp", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 30 ) )

        then:
        res.decision() == "ask"

        cleanup:
        service.shutdown()
    }

    def "interactive ALLOW with workspace rule resolves queued waiters and auto-allows subsequent calls"()
    {
        given:
        StubPublisher events = new StubPublisher( 1 )
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-12T12:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 50L )
        def executor = Executors.newFixedThreadPool( 2 )

        when: "two edits in the same workspace start waiting for Web UI approval"
        Future<ApprovalResolution> first = executor.submit( {
            service.waitForDecision( "call-1", "conv-1", "replace_file_content", "/repo/a.cpp", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 10 ) )
        } as java.util.concurrent.Callable<ApprovalResolution> )
        Future<ApprovalResolution> second = executor.submit( {
            service.waitForDecision( "call-2", "conv-1", "replace_file_content", "/repo/b.cpp", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 10 ) )
        } as java.util.concurrent.Callable<ApprovalResolution> )

        long deadline = System.currentTimeMillis() + 2000L
        while( service.listVisibleApprovals().size() < 2 && System.currentTimeMillis() < deadline )
        {
            Thread.sleep( 10L )
        }
        boolean resolved = service.resolveDecision( "call-1", HarnessApprovalDecision.ALLOW, "", true )
        ApprovalResolution res1 = first.get( 5, TimeUnit.SECONDS )
        ApprovalResolution res2 = second.get( 5, TimeUnit.SECONDS )

        then: "both queued edits resolve to auto_approve and session rule is recorded"
        resolved
        res1.decision() == "auto_approve"
        res2.decision() == "auto_approve"
        service.listVisibleApprovals().isEmpty()
        service.getSettings().sessionRules().size() == 1

        when: "a third edit arrives in the same workspace for the same tool"
        ApprovalResolution res3 = service.waitForDecision(
                "call-3", "conv-1", "replace_file_content", "/repo/c.cpp", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 10 ) )

        then: "it is auto-allowed immediately without blocking"
        res3.decision() == "auto_approve"

        when: "user clears session rules and denies a command"
        service.clearSessionRules()
        Future<ApprovalResolution> deniedFuture = executor.submit( {
            service.waitForDecision( "call-4", "conv-1", "run_command", "rm -rf /tmp/x", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 10 ) )
        } as java.util.concurrent.Callable<ApprovalResolution> )
        deadline = System.currentTimeMillis() + 2000L
        while( service.listVisibleApprovals().isEmpty() && System.currentTimeMillis() < deadline )
        {
            Thread.sleep( 10L )
        }
        service.resolveDecision( "call-4", HarnessApprovalDecision.DENY, "Not needed", false )
        ApprovalResolution denied = deniedFuture.get( 5, TimeUnit.SECONDS )

        then:
        service.getSettings().sessionRules().isEmpty()
        denied.decision() == "deny"
        denied.reason() == "Not needed"

        cleanup:
        executor.shutdownNow()
        service.shutdown()
    }

    def "disabling interactive mode releases waiting hooks to ASK and CSRF token verification rejects bad tokens"()
    {
        given:
        StubPublisher events = new StubPublisher( 1 )
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-12T12:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 0L )
        def executor = Executors.newSingleThreadExecutor()

        expect:
        service.verifyCsrfToken( service.getSettings().csrfToken() )
        !service.verifyCsrfToken( "wrong-token" )
        !service.verifyCsrfToken( "" )

        when:
        Future<ApprovalResolution> waiting = executor.submit( {
            service.waitForDecision( "call-x", "conv-1", "run_command", "cmake --build", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 10 ) )
        } as java.util.concurrent.Callable<ApprovalResolution> )
        long deadline = System.currentTimeMillis() + 2000L
        while( service.listVisibleApprovals().isEmpty() && System.currentTimeMillis() < deadline )
        {
            Thread.sleep( 10L )
        }
        service.setInteractiveEnabled( false )
        ApprovalResolution res = waiting.get( 5, TimeUnit.SECONDS )

        then:
        res.decision() == "ask"
        !service.getSettings().interactiveEnabled()

        cleanup:
        executor.shutdownNow()
        service.shutdown()
    }

    def "cancelling an interactive wait (hook disconnect) immediately demotes the approval to passive terminal mode"()
    {
        given:
        StubPublisher events = new StubPublisher( 1 )
        Clock fixedClock = Clock.fixed( Instant.parse( "2026-12-12T12:00:00Z" ), ZoneOffset.UTC )
        HarnessApprovalService service = new HarnessApprovalService( events, fixedClock, 0L )

        when:
        def cancellable = service.waitForDecisionAsync(
                "call-drop", "conv-1", "edit_file", "/repo/main.cpp", "/repo", "gemini-4-neon-high", Duration.ofSeconds( 60 ) )
                .subscribe().with( { _ -> } as Consumer<ApprovalResolution> )

        then:
        service.listVisibleApprovals().size() == 1
        service.listVisibleApprovals()[ 0 ].interactive()

        when: "the hook client disconnects (e.g. Antigravity timed out the hook)"
        cancellable.cancel()

        then: "banner immediately switches to passive (interactive=false) and stale clicks return false"
        service.listVisibleApprovals().size() == 1
        !service.listVisibleApprovals()[ 0 ].interactive()
        !service.resolveDecision( "call-drop", HarnessApprovalDecision.ALLOW, "", false )
        service.listVisibleApprovals().size() == 1

        cleanup:
        service.shutdown()
    }
}
