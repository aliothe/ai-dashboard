package se.acme.aidashboard.core;

import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintAttentionSummary;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.ModelTelemetry;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskHealth;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.domain.TaskStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Pure functional core computing human-attention alerts (stale claims, review loops, manual blockers) and per-model
 * telemetry from immutable task and event snapshots.
 *
 * <p>Thread safety: Stateless utility class; all methods are pure and thread-safe.</p>
 */
public final class ObservabilityPolicy
{
    /** Number of review rejections at or above which a non-terminal task is flagged as a review loop. */
    public static final int REVIEW_LOOP_THRESHOLD = 2;

    private ObservabilityPolicy()
    {
    }

    /**
     * Evaluates all tasks in a blueprint to identify stale claims, review loops, manual blockers, and draft blueprints
     * awaiting human approval.
     *
     * @param blueprint blueprint metadata; must not be {@code null}
     * @param tasks tasks belonging to {@code blueprint}; must not be {@code null}
     * @param blueprintEvents chronological events for {@code blueprint}; must not be {@code null}
     * @param now current UTC instant; must not be {@code null}
     * @param staleThreshold idle duration after which an active claimed task is considered stale; must not be {@code null}
     * @return immutable {@link BlueprintAttentionSummary}
     */
    public static BlueprintAttentionSummary evaluateBlueprintAttention(
            final Blueprint blueprint,
            final List<Task> tasks,
            final List<TaskEvent> blueprintEvents,
            final Instant now,
            final Duration staleThreshold )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        Objects.requireNonNull( tasks, "tasks must not be null" );
        Objects.requireNonNull( blueprintEvents, "blueprintEvents must not be null" );
        Objects.requireNonNull( now, "now must not be null" );
        Objects.requireNonNull( staleThreshold, "staleThreshold must not be null" );

        final Map<TaskId, Integer> rejectionCounts = new HashMap<>();
        final Map<TaskId, List<TaskEvent>> eventsByTask = new HashMap<>();
        for( final TaskEvent event : blueprintEvents )
        {
            eventsByTask.computeIfAbsent( event.taskId(), k -> new ArrayList<>() ).add( event );
            if( "CHANGES_REQUESTED".equals( event.eventType() ) )
            {
                rejectionCounts.merge( event.taskId(), 1, Integer::sum );
            }
        }

        final long staleSeconds = Math.max( 1L, staleThreshold.toSeconds() );
        final List<TaskId> awaitingUserInputIds = new ArrayList<>();
        final List<TaskId> manualBlockedIds = new ArrayList<>();
        final List<TaskId> staleIds = new ArrayList<>();
        final List<TaskId> reviewLoopIds = new ArrayList<>();
        final Map<TaskId, TaskHealth> healthMap = new LinkedHashMap<>();
        final Set<TaskId> distinctAttentionTasks = new HashSet<>();

        for( final Task task : tasks )
        {
            final int reviewCycles = rejectionCounts.getOrDefault( task.id(), 0 );
            final boolean isTerminal = task.status().isTerminal();
            final boolean reviewLoop = !isTerminal && reviewCycles >= REVIEW_LOOP_THRESHOLD;
            final long idleSeconds = Math.max( 0L, Duration.between( task.updatedAt(), now ).getSeconds() );
            final boolean activelyClaimed = task.status() == TaskStatus.IN_PROGRESS
                    || ( task.status() == TaskStatus.IN_REVIEW && task.reviewerAgent() != null );
            final boolean stale = blueprint.status() == BlueprintStatus.ACTIVE
                    && activelyClaimed
                    && idleSeconds >= staleSeconds;

            final TaskTiming timing = computeTaskTiming(
                    task, eventsByTask.getOrDefault( task.id(), List.of() ), now );

            if( task.status() == TaskStatus.BLOCKED && task.blockedReason() == BlockedReason.AWAITING_USER_INPUT )
            {
                awaitingUserInputIds.add( task.id() );
                distinctAttentionTasks.add( task.id() );
            }
            else if( task.status() == TaskStatus.BLOCKED && task.blockedReason() == BlockedReason.MANUAL )
            {
                manualBlockedIds.add( task.id() );
                distinctAttentionTasks.add( task.id() );
            }
            if( stale )
            {
                staleIds.add( task.id() );
                distinctAttentionTasks.add( task.id() );
            }
            if( reviewLoop )
            {
                reviewLoopIds.add( task.id() );
                distinctAttentionTasks.add( task.id() );
            }

            healthMap.put( task.id(), new TaskHealth(
                    task.id(),
                    reviewCycles,
                    reviewLoop,
                    stale,
                    idleSeconds,
                    timing.codingSeconds(),
                    timing.reviewSeconds(),
                    timing.codingSeconds() + timing.reviewSeconds(),
                    timing.leadTimeSeconds() ) );
        }

        final boolean awaitingApproval = blueprint.status() == BlueprintStatus.DRAFT;
        final int needsHumanCount = ( awaitingApproval ? 1 : 0 ) + distinctAttentionTasks.size();

        return new BlueprintAttentionSummary(
                needsHumanCount,
                awaitingApproval,
                awaitingUserInputIds,
                manualBlockedIds,
                staleIds,
                reviewLoopIds,
                healthMap );
    }

    /**
     * Aggregates lightweight per-model Coder and Reviewer telemetry across a project's tasks and events.
     *
     * @param projectTasks all tasks belonging to the project; must not be {@code null}
     * @param projectEvents all task events belonging to the project; must not be {@code null}
     * @return unmodifiable list of {@link ModelTelemetry} ordered by model ID
     */
    public static List<ModelTelemetry> computeModelTelemetry(
            final List<Task> projectTasks,
            final List<TaskEvent> projectEvents )
    {
        Objects.requireNonNull( projectTasks, "projectTasks must not be null" );
        Objects.requireNonNull( projectEvents, "projectEvents must not be null" );

        final Map<TaskId, Integer> rejectionsPerTask = new HashMap<>();
        final Map<TaskId, List<TaskEvent>> eventsByTask = new HashMap<>();
        final Map<String, Set<TaskId>> reviewedTasksByModel = new HashMap<>();
        final Map<String, Integer> approvalsByModel = new HashMap<>();
        final Map<String, Integer> changeRequestsIssuedByModel = new HashMap<>();
        final Map<String, Integer> manualBlocksByModel = new HashMap<>();
        final Map<String, Long> reviewSecondsSumByModel = new HashMap<>();
        final Map<String, Integer> reviewDurationCountByModel = new HashMap<>();
        final Set<String> allModelIds = new TreeSet<>( Comparator.naturalOrder() );

        for( final TaskEvent event : projectEvents )
        {
            eventsByTask.computeIfAbsent( event.taskId(), k -> new ArrayList<>() ).add( event );
            if( "CHANGES_REQUESTED".equals( event.eventType() ) )
            {
                rejectionsPerTask.merge( event.taskId(), 1, Integer::sum );
                if( event.modelId() != null && !event.modelId().isBlank() )
                {
                    allModelIds.add( event.modelId() );
                    changeRequestsIssuedByModel.merge( event.modelId(), 1, Integer::sum );
                    reviewedTasksByModel.computeIfAbsent( event.modelId(), k -> new HashSet<>() ).add( event.taskId() );
                }
            }
            else if( "APPROVED".equals( event.eventType() ) )
            {
                if( event.modelId() != null && !event.modelId().isBlank() )
                {
                    allModelIds.add( event.modelId() );
                    approvalsByModel.merge( event.modelId(), 1, Integer::sum );
                    reviewedTasksByModel.computeIfAbsent( event.modelId(), k -> new HashSet<>() ).add( event.taskId() );
                }
            }
            else if( "BLOCKED_MANUAL".equals( event.eventType() ) )
            {
                if( event.modelId() != null && !event.modelId().isBlank() )
                {
                    allModelIds.add( event.modelId() );
                    manualBlocksByModel.merge( event.modelId(), 1, Integer::sum );
                }
            }
        }

        final Map<String, Integer> codedCountByModel = new HashMap<>();
        final Map<String, Integer> approvedCodedByModel = new HashMap<>();
        final Map<String, Integer> firstPassApprovedByModel = new HashMap<>();
        final Map<String, Integer> changeRequestsReceivedByModel = new HashMap<>();
        final Map<String, Long> codingSecondsSumByModel = new HashMap<>();
        final Map<String, Integer> codingDurationCountByModel = new HashMap<>();

        for( final Task task : projectTasks )
        {
            final List<TaskEvent> taskEvents = eventsByTask.getOrDefault( task.id(), List.of() );
            final TaskTiming timing = computeTaskTiming( task, taskEvents, null );
            for( final ReviewInterval interval : timing.reviewIntervals() )
            {
                if( interval.modelId() != null && !interval.modelId().isBlank() )
                {
                    reviewSecondsSumByModel.merge( interval.modelId(), interval.seconds(), Long::sum );
                    reviewDurationCountByModel.merge( interval.modelId(), 1, Integer::sum );
                }
            }

            if( task.coderModelId() != null && !task.coderModelId().isBlank() )
            {
                final String coderModel = task.coderModelId();
                allModelIds.add( coderModel );
                codedCountByModel.merge( coderModel, 1, Integer::sum );
                final int taskRejections = rejectionsPerTask.getOrDefault( task.id(), 0 );
                changeRequestsReceivedByModel.merge( coderModel, taskRejections, Integer::sum );
                if( task.status() == TaskStatus.DONE )
                {
                    approvedCodedByModel.merge( coderModel, 1, Integer::sum );
                    if( timing.hasCodingInterval() )
                    {
                        codingSecondsSumByModel.merge( coderModel, timing.codingSeconds(), Long::sum );
                        codingDurationCountByModel.merge( coderModel, 1, Integer::sum );
                    }
                    if( taskRejections == 0 )
                    {
                        firstPassApprovedByModel.merge( coderModel, 1, Integer::sum );
                    }
                }
            }
            if( task.reviewerModelId() != null && !task.reviewerModelId().isBlank() )
            {
                allModelIds.add( task.reviewerModelId() );
            }
        }

        final List<ModelTelemetry> rows = new ArrayList<>( allModelIds.size() );
        for( final String modelId : allModelIds )
        {
            final int coded = codedCountByModel.getOrDefault( modelId, 0 );
            final int approvedAsCoder = approvedCodedByModel.getOrDefault( modelId, 0 );
            final int firstPass = firstPassApprovedByModel.getOrDefault( modelId, 0 );
            final Integer firstPassRate = approvedAsCoder == 0
                    ? null
                    : ( int ) Math.round( ( firstPass * 100.0 ) / approvedAsCoder );
            final int codingCount = codingDurationCountByModel.getOrDefault( modelId, 0 );
            final Long avgCodingSeconds = codingCount == 0
                    ? null
                    : Math.round( codingSecondsSumByModel.getOrDefault( modelId, 0L ) / ( double ) codingCount );
            final int reviewCount = reviewDurationCountByModel.getOrDefault( modelId, 0 );
            final Long avgReviewSeconds = reviewCount == 0
                    ? null
                    : Math.round( reviewSecondsSumByModel.getOrDefault( modelId, 0L ) / ( double ) reviewCount );
            final int reviewed = reviewedTasksByModel.getOrDefault( modelId, Set.of() ).size();
            rows.add( new ModelTelemetry(
                    modelId,
                    coded,
                    approvedAsCoder,
                    changeRequestsReceivedByModel.getOrDefault( modelId, 0 ),
                    firstPassRate,
                    avgCodingSeconds,
                    reviewed,
                    approvalsByModel.getOrDefault( modelId, 0 ),
                    changeRequestsIssuedByModel.getOrDefault( modelId, 0 ),
                    avgReviewSeconds,
                    manualBlocksByModel.getOrDefault( modelId, 0 ) ) );
        }
        return List.copyOf( rows );
    }

    private record ReviewInterval( String modelId, long seconds )
    {
    }

    private record TaskTiming(
            long codingSeconds,
            long reviewSeconds,
            long leadTimeSeconds,
            boolean hasCodingInterval,
            List<ReviewInterval> reviewIntervals )
    {
    }

    private static TaskTiming computeTaskTiming(
            final Task task,
            final List<TaskEvent> rawEvents,
            final Instant now )
    {
        final List<TaskEvent> sorted = new ArrayList<>( rawEvents );
        sorted.sort( Comparator.comparing( TaskEvent::createdAt ) );

        Instant activeCodingStart = null;
        Instant submittedForReviewAt = null;
        Instant activeReviewStart = null;
        long codingSeconds = 0L;
        long reviewSeconds = 0L;
        boolean hasCodingInterval = false;
        final List<ReviewInterval> reviewIntervals = new ArrayList<>();

        for( final TaskEvent ev : sorted )
        {
            final String type = ev.eventType();
            final Instant ts = ev.createdAt();
            switch( type )
            {
                case "CLAIMED_FOR_CODING", "STARTED" ->
                {
                    if( activeCodingStart == null )
                    {
                        activeCodingStart = ts;
                        hasCodingInterval = true;
                    }
                }
                case "SUBMITTED_FOR_REVIEW" ->
                {
                    if( activeCodingStart != null )
                    {
                        codingSeconds += nonNegativeSeconds( activeCodingStart, ts );
                        activeCodingStart = null;
                    }
                    submittedForReviewAt = ts;
                }
                case "PREEMPTED", "BLOCKED_MANUAL", "AWAITING_USER_INPUT", "CLAIM_RELEASED" ->
                {
                    if( activeCodingStart != null )
                    {
                        codingSeconds += nonNegativeSeconds( activeCodingStart, ts );
                        activeCodingStart = null;
                    }
                    if( "AWAITING_USER_INPUT".equals( type ) && activeReviewStart != null )
                    {
                        reviewSeconds += nonNegativeSeconds( activeReviewStart, ts );
                        activeReviewStart = null;
                    }
                }
                case "CLAIMED_FOR_REVIEW" ->
                {
                    if( activeReviewStart == null )
                    {
                        activeReviewStart = ts;
                    }
                }
                case "REVIEW_CLAIM_RELEASED" ->
                {
                    if( activeReviewStart != null )
                    {
                        reviewSeconds += nonNegativeSeconds( activeReviewStart, ts );
                        activeReviewStart = null;
                    }
                }
                case "APPROVED", "CHANGES_REQUESTED" ->
                {
                    final Instant reviewStart = activeReviewStart != null ? activeReviewStart : submittedForReviewAt;
                    if( reviewStart != null )
                    {
                        final long elapsed = nonNegativeSeconds( reviewStart, ts );
                        reviewSeconds += elapsed;
                        reviewIntervals.add( new ReviewInterval( ev.modelId(), elapsed ) );
                    }
                    activeReviewStart = null;
                    submittedForReviewAt = null;
                }
                case "CANCELLED" ->
                {
                    if( activeCodingStart != null )
                    {
                        codingSeconds += nonNegativeSeconds( activeCodingStart, ts );
                        activeCodingStart = null;
                    }
                    if( activeReviewStart != null )
                    {
                        reviewSeconds += nonNegativeSeconds( activeReviewStart, ts );
                        activeReviewStart = null;
                    }
                    submittedForReviewAt = null;
                }
                default ->
                {
                    // Non-transition event (CREATED, PROGRESS, UPDATED, HUMAN_GUIDANCE, etc.)
                }
            }
        }

        if( now != null )
        {
            if( task.status() == TaskStatus.IN_PROGRESS && activeCodingStart != null )
            {
                codingSeconds += nonNegativeSeconds( activeCodingStart, now );
            }
            if( task.status() == TaskStatus.IN_REVIEW && activeReviewStart != null )
            {
                reviewSeconds += nonNegativeSeconds( activeReviewStart, now );
            }
        }

        final Instant leadEnd = ( task.status().isTerminal() && task.completedAt() != null )
                ? task.completedAt()
                : ( now != null ? now : task.updatedAt() );
        final long leadTimeSeconds = nonNegativeSeconds( task.createdAt(), leadEnd );

        return new TaskTiming( codingSeconds, reviewSeconds, leadTimeSeconds, hasCodingInterval, reviewIntervals );
    }

    private static long nonNegativeSeconds( final Instant start, final Instant end )
    {
        if( start == null || end == null )
        {
            return 0L;
        }
        return Math.max( 0L, Duration.between( start, end ).getSeconds() );
    }
}
