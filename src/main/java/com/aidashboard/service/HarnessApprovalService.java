package com.aidashboard.service;

import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.PendingToolApproval;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Tracks in-flight harness tool calls reported by lifecycle hooks ({@code PreToolUse} / {@code PostToolUse} /
 * {@code Stop}) and notifies the browser UI via SSE when a call remains pending past a brief grace window (indicating
 * an interactive permission prompt such as approving a file edit).
 *
 * <p>Thread safety: Thread-safe via {@link ConcurrentHashMap} and a single-threaded daemon scheduler.</p>
 */
@Singleton
public final class HarnessApprovalService
{
    private static final Duration STALE_TTL = Duration.ofMinutes( 15 );

    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final long graceDelayMillis;
    private final Map<String, TrackedApproval> pendingByToolCallId = new ConcurrentHashMap<>();
    private final ScheduledExecutorService scheduler;

    private record TrackedApproval( PendingToolApproval approval, boolean announced )
    {
    }

    /**
     * Creates a new {@link HarnessApprovalService}.
     *
     * @param eventPublisher live SSE event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     * @param graceDelayMillis delay in milliseconds before surfacing a pending tool call in the UI (avoids flicker on
     *        instant auto-approved edits)
     */
    @Inject
    public HarnessApprovalService(
            final DashboardEventPublisher eventPublisher,
            final Clock clock,
            @ConfigProperty( name = "dashboard.approval-grace-ms", defaultValue = "1500" ) final long graceDelayMillis )
    {
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
        this.graceDelayMillis = Math.max( 0L, graceDelayMillis );
        this.scheduler = Executors.newSingleThreadScheduledExecutor( runnable ->
        {
            final Thread t = new Thread( runnable, "harness-approval-watcher" );
            t.setDaemon( true );
            return t;
        } );
    }

    /**
     * Records the start of a harness tool call ({@code PreToolUse}). If the call is still pending after the grace
     * window, broadcasts a {@code harness.approval_pending} SSE event.
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name (for example {@code "edit_file"})
     * @param target file path or command snippet
     * @param workspacePath workspace directory path
     * @param modelName model identifier
     * @return recorded {@link PendingToolApproval}
     */
    public PendingToolApproval recordToolStart(
            final String toolCallId,
            final String conversationId,
            final String toolName,
            final String target,
            final String workspacePath,
            final String modelName )
    {
        pruneExpired();
        final Instant now = clock.instant();
        final PendingToolApproval approval = new PendingToolApproval(
                toolCallId, conversationId, toolName, target, workspacePath, modelName, now );

        if( graceDelayMillis == 0L )
        {
            pendingByToolCallId.put( approval.toolCallId(), new TrackedApproval( approval, true ) );
            publishPendingEvent( approval );
        }
        else
        {
            pendingByToolCallId.put( approval.toolCallId(), new TrackedApproval( approval, false ) );
            scheduler.schedule( () -> announceIfStillPending( approval.toolCallId() ),
                    graceDelayMillis, TimeUnit.MILLISECONDS );
        }
        return approval;
    }

    /**
     * Clears a completed or dismissed tool call ({@code PostToolUse}) and broadcasts a
     * {@code harness.approval_resolved} SSE event if the call had been surfaced to the UI.
     *
     * @param toolCallId unique tool call identifier
     * @return {@code true} if an entry was removed
     */
    public boolean recordToolEnd( final String toolCallId )
    {
        if( toolCallId == null || toolCallId.isBlank() )
        {
            return false;
        }
        final TrackedApproval removed = pendingByToolCallId.remove( toolCallId.trim() );
        if( removed != null && removed.announced() )
        {
            eventPublisher.publish( DashboardEvent.of(
                    "harness.approval_resolved",
                    null,
                    null,
                    null,
                    "Resolved harness approval for " + removed.approval().toolName()
                            + formatTargetSuffix( removed.approval().target() ),
                    clock.instant() ) );
        }
        return removed != null;
    }

    /**
     * Clears all pending tool calls belonging to a conversation when its turn stops ({@code Stop}).
     *
     * @param conversationId harness conversation identifier
     * @return number of pending entries cleared
     */
    public int clearConversation( final String conversationId )
    {
        if( conversationId == null || conversationId.isBlank() )
        {
            return 0;
        }
        final String cleanId = conversationId.trim();
        int removedCount = 0;
        boolean anyAnnounced = false;
        for( final Map.Entry<String, TrackedApproval> entry : pendingByToolCallId.entrySet() )
        {
            if( cleanId.equals( entry.getValue().approval().conversationId() ) )
            {
                if( pendingByToolCallId.remove( entry.getKey(), entry.getValue() ) )
                {
                    removedCount++;
                    if( entry.getValue().announced() )
                    {
                        anyAnnounced = true;
                    }
                }
            }
        }
        if( anyAnnounced )
        {
            eventPublisher.publish( DashboardEvent.of(
                    "harness.approval_resolved",
                    null,
                    null,
                    null,
                    "Cleared pending harness approvals for conversation " + cleanId,
                    clock.instant() ) );
        }
        return removedCount;
    }

    /**
     * Lists all pending tool approvals that have passed the grace window and have not expired.
     *
     * @return unmodifiable list of {@link PendingToolApproval} ordered oldest first
     */
    public List<PendingToolApproval> listVisibleApprovals()
    {
        pruneExpired();
        final Instant now = clock.instant();
        return pendingByToolCallId.values().stream()
                .filter( tracked -> tracked.announced()
                        || Duration.between( tracked.approval().startedAt(), now ).toMillis() >= graceDelayMillis )
                .map( TrackedApproval::approval )
                .sorted( Comparator.comparing( PendingToolApproval::startedAt ) )
                .toList();
    }

    @PreDestroy
    void shutdown()
    {
        scheduler.shutdownNow();
    }

    private void announceIfStillPending( final String toolCallId )
    {
        final TrackedApproval updated = pendingByToolCallId.computeIfPresent( toolCallId, ( id, tracked ) ->
                tracked.announced() ? tracked : new TrackedApproval( tracked.approval(), true ) );
        if( updated != null )
        {
            publishPendingEvent( updated.approval() );
        }
    }

    private void publishPendingEvent( final PendingToolApproval approval )
    {
        eventPublisher.publish( DashboardEvent.of(
                "harness.approval_pending",
                null,
                null,
                null,
                "Harness awaiting approval for " + approval.toolName() + formatTargetSuffix( approval.target() ),
                clock.instant() ) );
    }

    private void pruneExpired()
    {
        final Instant cutoff = clock.instant().minus( STALE_TTL );
        pendingByToolCallId.entrySet().removeIf( entry -> entry.getValue().approval().startedAt().isBefore( cutoff ) );
    }

    private static String formatTargetSuffix( final String target )
    {
        return ( target == null || target.isBlank() ) ? "" : " (" + target + ")";
    }
}
