package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.ApprovalResolution;
import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.HarnessApprovalDecision;
import se.acme.aidashboard.domain.HarnessApprovalSettings;
import se.acme.aidashboard.domain.PendingToolApproval;
import se.acme.aidashboard.domain.WorkspaceToolRule;
import io.smallrye.mutiny.Uni;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.inject.ConfigProperty;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tracks in-flight harness tool calls reported by lifecycle hooks ({@code PreToolUse} / {@code PostToolUse} /
 * {@code Stop}) and optionally coordinates interactive Allow/Deny decisions from the local Web UI with ephemeral
 * per-workspace session rules and automatic fallback to terminal prompts when no browser is connected.
 *
 * <p>Thread safety: Thread-safe via concurrent maps, {@link AtomicBoolean}, and a single-threaded daemon scheduler.</p>
 */
@Singleton
public final class HarnessApprovalService
{
    private static final Duration STALE_TTL = Duration.ofMinutes( 15 );
    private static final long MIN_WAIT_SECONDS = 1L;
    private static final long MAX_WAIT_SECONDS = 300L;

    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;
    private final long graceDelayMillis;
    private final AtomicBoolean interactiveEnabled = new AtomicBoolean( true );
    private final String csrfToken;
    private final Map<String, TrackedApproval> pendingByToolCallId = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<ApprovalResolution>> waitersByToolCallId = new ConcurrentHashMap<>();
    private final Set<WorkspaceToolRule> sessionRules = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService scheduler;

    private record TrackedApproval( PendingToolApproval approval, boolean announced )
    {
    }

    /**
     * Creates a new {@link HarnessApprovalService}.
     *
     * @param eventPublisher live SSE event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     * @param graceDelayMillis delay in milliseconds before surfacing a passive pending tool call in the UI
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
        this.csrfToken = generateCsrfToken();
        this.scheduler = Executors.newSingleThreadScheduledExecutor( runnable ->
        {
            final Thread t = new Thread( runnable, "harness-approval-watcher" );
            t.setDaemon( true );
            return t;
        } );
    }

    /**
     * Records a passive {@code PreToolUse} tool call. If still pending after the grace window, broadcasts a
     * {@code harness.approval_pending} SSE event.
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name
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
                toolCallId, conversationId, toolName, target, workspacePath, modelName, now, false );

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
     * Asynchronously waits for an interactive Web UI Allow/Deny/Ask decision for a {@code PreToolUse} hook.
     *
     * <p>Immediately falls back to {@link HarnessApprovalDecision#ASK} (and tracks passively) when interactive mode is
     * disabled or no browser SSE subscriber is connected. Immediately returns {@link HarnessApprovalDecision#ALLOW}
     * when a matching ephemeral workspace+tool session rule exists. Automatically demotes the approval to passive
     * terminal-handling mode if the HTTP client disconnects (for example, if the harness kills a timed-out hook).</p>
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name
     * @param target file path or command snippet
     * @param workspacePath workspace directory path
     * @param modelName model identifier
     * @param waitTimeout maximum time to wait for a browser decision before falling back to terminal
     * @return reactive {@link Uni} resolving to {@link ApprovalResolution}
     */
    public Uni<ApprovalResolution> waitForDecisionAsync(
            final String toolCallId,
            final String conversationId,
            final String toolName,
            final String target,
            final String workspacePath,
            final String modelName,
            final Duration waitTimeout )
    {
        pruneExpired();
        final Instant now = clock.instant();
        final PendingToolApproval candidate = new PendingToolApproval(
                toolCallId, conversationId, toolName, target, workspacePath, modelName, now, true );

        if( !interactiveEnabled.get() || eventPublisher.activeSubscriberCount() <= 0 )
        {
            recordToolStart( toolCallId, conversationId, toolName, target, workspacePath, modelName );
            return Uni.createFrom().item( ApprovalResolution.of( HarnessApprovalDecision.ASK, "" ) );
        }

        if( !candidate.workspacePath().isEmpty()
                && sessionRules.contains( new WorkspaceToolRule( candidate.workspacePath(), candidate.toolName() ) ) )
        {
            return Uni.createFrom().item( ApprovalResolution.of(
                    HarnessApprovalDecision.ALLOW,
                    "Auto-allowed by dashboard session rule for " + candidate.toolName() ) );
        }

        final CompletableFuture<ApprovalResolution> waiter = new CompletableFuture<>();
        waitersByToolCallId.put( candidate.toolCallId(), waiter );
        pendingByToolCallId.put( candidate.toolCallId(), new TrackedApproval( candidate, true ) );
        publishPendingEvent( candidate );

        final long clampedSeconds = waitTimeout == null
                ? 120L
                : Math.max( MIN_WAIT_SECONDS, Math.min( MAX_WAIT_SECONDS, waitTimeout.toSeconds() ) );
        return Uni.createFrom().completionStage( () -> waiter )
                .ifNoItem().after( Duration.ofSeconds( clampedSeconds ) )
                .recoverWithItem( () -> onWaitTimeout( candidate, waiter ) )
                .onCancellation().invoke( () -> onWaitCancelled( candidate, waiter ) );
    }

    /**
     * Blocking convenience wrapper around {@link #waitForDecisionAsync} for synchronous callers and unit tests.
     *
     * @param toolCallId unique tool call identifier
     * @param conversationId harness conversation identifier
     * @param toolName tool name
     * @param target file path or command snippet
     * @param workspacePath workspace directory path
     * @param modelName model identifier
     * @param waitTimeout maximum time to wait for a browser decision before falling back to terminal
     * @return {@link ApprovalResolution}
     */
    public ApprovalResolution waitForDecision(
            final String toolCallId,
            final String conversationId,
            final String toolName,
            final String target,
            final String workspacePath,
            final String modelName,
            final Duration waitTimeout )
    {
        return waitForDecisionAsync(
                toolCallId, conversationId, toolName, target, workspacePath, modelName, waitTimeout )
                .await().indefinitely();
    }

    private ApprovalResolution onWaitTimeout(
            final PendingToolApproval candidate,
            final CompletableFuture<ApprovalResolution> waiter )
    {
        if( waitersByToolCallId.remove( candidate.toolCallId(), waiter ) )
        {
            demoteToPassive( candidate );
            eventPublisher.publish( DashboardEvent.of(
                    "harness.approval_pending",
                    null,
                    null,
                    null,
                    "Dashboard wait timed out for " + candidate.toolName() + "; falling back to terminal",
                    clock.instant() ) );
        }
        return ApprovalResolution.of(
                HarnessApprovalDecision.ASK,
                "Timed out waiting in dashboard; handling in terminal" );
    }

    private void onWaitCancelled(
            final PendingToolApproval candidate,
            final CompletableFuture<ApprovalResolution> waiter )
    {
        if( waitersByToolCallId.remove( candidate.toolCallId(), waiter ) )
        {
            demoteToPassive( candidate );
            eventPublisher.publish( DashboardEvent.of(
                    "harness.approval_pending",
                    null,
                    null,
                    null,
                    "Harness hook disconnected for " + candidate.toolName() + "; approve in terminal",
                    clock.instant() ) );
        }
    }

    private void demoteToPassive( final PendingToolApproval candidate )
    {
        final PendingToolApproval passive = new PendingToolApproval(
                candidate.toolCallId(),
                candidate.conversationId(),
                candidate.toolName(),
                candidate.target(),
                candidate.workspacePath(),
                candidate.modelName(),
                candidate.startedAt(),
                false );
        pendingByToolCallId.put( candidate.toolCallId(), new TrackedApproval( passive, true ) );
    }

    /**
     * Resolves a waiting interactive approval from the Web UI, optionally recording an in-memory workspace+tool
     * session allow rule that also resolves any other queued approvals matching the same rule.
     *
     * @param toolCallId waiting tool call identifier
     * @param decision chosen decision ({@code ALLOW}, {@code DENY}, or {@code ASK})
     * @param reason optional explanation (used when denying)
     * @param allowForWorkspace when {@code true} and {@code decision == ALLOW}, adds an in-memory session allow rule
     * @return {@code true} if a pending entry was resolved
     */
    public boolean resolveDecision(
            final String toolCallId,
            final HarnessApprovalDecision decision,
            final String reason,
            final boolean allowForWorkspace )
    {
        Objects.requireNonNull( decision, "decision must not be null" );
        if( toolCallId == null || toolCallId.isBlank() )
        {
            return false;
        }
        final String cleanId = toolCallId.trim();
        final CompletableFuture<ApprovalResolution> waiter = waitersByToolCallId.remove( cleanId );
        if( waiter == null )
        {
            return false;
        }
        final TrackedApproval tracked = pendingByToolCallId.remove( cleanId );

        final String cleanReason = ( reason == null || reason.isBlank() )
                ? defaultReason( decision )
                : reason.trim();
        final ApprovalResolution resolution = ApprovalResolution.of( decision, cleanReason );

        WorkspaceToolRule newRule = null;
        if( decision == HarnessApprovalDecision.ALLOW
                && allowForWorkspace
                && tracked != null
                && !tracked.approval().workspacePath().isEmpty() )
        {
            newRule = new WorkspaceToolRule( tracked.approval().workspacePath(), tracked.approval().toolName() );
            sessionRules.add( newRule );
        }

        if( waiter != null )
        {
            waiter.complete( resolution );
        }

        if( decision == HarnessApprovalDecision.ASK && tracked != null )
        {
            final PendingToolApproval passive = new PendingToolApproval(
                    tracked.approval().toolCallId(),
                    tracked.approval().conversationId(),
                    tracked.approval().toolName(),
                    tracked.approval().target(),
                    tracked.approval().workspacePath(),
                    tracked.approval().modelName(),
                    tracked.approval().startedAt(),
                    false );
            pendingByToolCallId.put( cleanId, new TrackedApproval( passive, true ) );
        }

        if( newRule != null )
        {
            resolveMatchingWaiters( newRule );
        }

        final String toolDesc = tracked == null
                ? cleanId
                : tracked.approval().toolName() + formatTargetSuffix( tracked.approval().target() );
        eventPublisher.publish( DashboardEvent.of(
                "harness.approval_resolved",
                null,
                null,
                null,
                "Web UI decided " + decision.name() + " for " + toolDesc,
                clock.instant() ) );
        return true;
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
        final String cleanId = toolCallId.trim();
        final CompletableFuture<ApprovalResolution> waiter = waitersByToolCallId.remove( cleanId );
        if( waiter != null )
        {
            waiter.complete( ApprovalResolution.of( HarnessApprovalDecision.ASK, "Dismissed in dashboard" ) );
        }
        final TrackedApproval removed = pendingByToolCallId.remove( cleanId );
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
        return removed != null || waiter != null;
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
                    final CompletableFuture<ApprovalResolution> waiter = waitersByToolCallId.remove( entry.getKey() );
                    if( waiter != null )
                    {
                        waiter.complete( ApprovalResolution.of( HarnessApprovalDecision.ASK, "Conversation stopped" ) );
                    }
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

    /**
     * Returns current Web UI approval settings, active browser count, session allow rules, and CSRF token.
     *
     * @return immutable {@link HarnessApprovalSettings}
     */
    public HarnessApprovalSettings getSettings()
    {
        final List<WorkspaceToolRule> orderedRules = sessionRules.stream()
                .sorted( Comparator.comparing( WorkspaceToolRule::workspacePath )
                        .thenComparing( WorkspaceToolRule::toolName ) )
                .toList();
        return new HarnessApprovalSettings(
                interactiveEnabled.get(),
                eventPublisher.activeSubscriberCount(),
                orderedRules,
                csrfToken );
    }

    /**
     * Enables or disables interactive Web UI approvals. When disabled, any currently waiting hooks fall back to
     * {@link HarnessApprovalDecision#ASK} immediately.
     *
     * @param enabled {@code true} to enable interactive Web UI approvals
     * @return updated {@link HarnessApprovalSettings}
     */
    public HarnessApprovalSettings setInteractiveEnabled( final boolean enabled )
    {
        interactiveEnabled.set( enabled );
        if( !enabled )
        {
            for( final Map.Entry<String, CompletableFuture<ApprovalResolution>> entry : waitersByToolCallId.entrySet() )
            {
                if( waitersByToolCallId.remove( entry.getKey(), entry.getValue() ) )
                {
                    entry.getValue().complete( ApprovalResolution.of(
                            HarnessApprovalDecision.ASK,
                            "Web UI approvals disabled; handling in terminal" ) );
                    pendingByToolCallId.computeIfPresent( entry.getKey(), ( id, tracked ) ->
                            new TrackedApproval( new PendingToolApproval(
                                    tracked.approval().toolCallId(),
                                    tracked.approval().conversationId(),
                                    tracked.approval().toolName(),
                                    tracked.approval().target(),
                                    tracked.approval().workspacePath(),
                                    tracked.approval().modelName(),
                                    tracked.approval().startedAt(),
                                    false ), true ) );
                }
            }
        }
        eventPublisher.publish( DashboardEvent.of(
                "harness.settings_updated",
                null,
                null,
                null,
                "Web UI approvals " + ( enabled ? "enabled" : "disabled (terminal mode)" ),
                clock.instant() ) );
        return getSettings();
    }

    /**
     * Clears all ephemeral workspace+tool session allow rules.
     *
     * @return updated {@link HarnessApprovalSettings}
     */
    public HarnessApprovalSettings clearSessionRules()
    {
        sessionRules.clear();
        eventPublisher.publish( DashboardEvent.of(
                "harness.settings_updated",
                null,
                null,
                null,
                "Cleared all Web UI session approval rules",
                clock.instant() ) );
        return getSettings();
    }

    /**
     * Verifies the per-process CSRF token using constant-time byte comparison.
     *
     * @param candidate header token supplied by the browser
     * @return {@code true} if {@code candidate} matches the active token
     */
    public boolean verifyCsrfToken( final String candidate )
    {
        if( candidate == null || candidate.isBlank() )
        {
            return false;
        }
        return MessageDigest.isEqual(
                csrfToken.getBytes( StandardCharsets.UTF_8 ),
                candidate.trim().getBytes( StandardCharsets.UTF_8 ) );
    }

    @PreDestroy
    void shutdown()
    {
        for( final CompletableFuture<ApprovalResolution> waiter : waitersByToolCallId.values() )
        {
            waiter.complete( ApprovalResolution.of( HarnessApprovalDecision.ASK, "Dashboard shutting down" ) );
        }
        waitersByToolCallId.clear();
        scheduler.shutdownNow();
    }

    private void resolveMatchingWaiters( final WorkspaceToolRule rule )
    {
        for( final Map.Entry<String, TrackedApproval> entry : pendingByToolCallId.entrySet() )
        {
            final PendingToolApproval other = entry.getValue().approval();
            if( other.interactive()
                    && rule.workspacePath().equals( other.workspacePath() )
                    && rule.toolName().equals( other.toolName() ) )
            {
                final CompletableFuture<ApprovalResolution> otherWaiter = waitersByToolCallId.remove( entry.getKey() );
                if( otherWaiter != null )
                {
                    pendingByToolCallId.remove( entry.getKey(), entry.getValue() );
                    otherWaiter.complete( ApprovalResolution.of(
                            HarnessApprovalDecision.ALLOW,
                            "Auto-allowed by dashboard session rule for " + rule.toolName() ) );
                }
            }
        }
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
        pendingByToolCallId.entrySet().removeIf( entry ->
                !entry.getValue().approval().interactive()
                        && entry.getValue().approval().startedAt().isBefore( cutoff ) );
    }

    private static String defaultReason( final HarnessApprovalDecision decision )
    {
        return switch( decision )
        {
            case ALLOW -> "Approved by user in AI Dashboard Web UI";
            case DENY -> "Denied by user in AI Dashboard Web UI";
            case ASK -> "Deferred to terminal prompt";
        };
    }

    private static String formatTargetSuffix( final String target )
    {
        return ( target == null || target.isBlank() ) ? "" : " (" + target + ")";
    }

    private static String generateCsrfToken()
    {
        final byte[] bytes = new byte[ 24 ];
        new SecureRandom().nextBytes( bytes );
        return HexFormat.of().formatHex( bytes );
    }
}
