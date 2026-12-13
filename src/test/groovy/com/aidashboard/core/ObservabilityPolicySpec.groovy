package com.aidashboard.core

import se.acme.aidashboard.core.ObservabilityPolicy
import se.acme.aidashboard.domain.BlockedReason
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintAttentionSummary
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.ModelTelemetry
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskEvent
import se.acme.aidashboard.domain.TaskEvidence
import se.acme.aidashboard.domain.TaskId
import se.acme.aidashboard.domain.TaskStatus
import spock.lang.Specification

import java.time.Duration
import java.time.Instant

class ObservabilityPolicySpec extends Specification
{
    private static final Instant T0 = Instant.parse( "2026-12-11T10:00:00Z" )
    private static final ProjectId PROJ_ID = ProjectId.random()
    private static final BlueprintId BLUEPRINT_ID = BlueprintId.random()

    def "evaluateBlueprintAttention detects stale active claims, review loops, manual blockers, and draft blueprints"()
    {
        given:
        Blueprint activeBlueprint = new Blueprint( BLUEPRINT_ID, PROJ_ID, "Blueprint", "", BlueprintStatus.ACTIVE, 3, true, T0, T0 )
        Instant now = T0.plus( Duration.ofMinutes( 25 ) )
        Task staleRunning = task( TaskStatus.IN_PROGRESS, BlockedReason.NONE, "coder-1", "claude-sonnet-4", null, null, T0 )
        Task freshRunning = task( TaskStatus.IN_PROGRESS, BlockedReason.NONE, "coder-2", "claude-sonnet-4", null, null, now.minusSeconds( 60 ) )
        Task manualBlocked = task( TaskStatus.BLOCKED, BlockedReason.MANUAL, "coder-1", "claude-sonnet-4", null, null, T0 )
        Task waitingOnUser = task( TaskStatus.BLOCKED, BlockedReason.AWAITING_USER_INPUT, "coder-1", "claude-sonnet-4", null, null, T0 )
        Task bouncingTask = task( TaskStatus.TODO, BlockedReason.NONE, "coder-1", "claude-sonnet-4", null, null, now.minusSeconds( 30 ) )

        List<TaskEvent> events = [
                event( bouncingTask.id(), "rev-1", "REVIEWER", "gemini-2.5-pro", "CHANGES_REQUESTED" ),
                event( bouncingTask.id(), "rev-1", "REVIEWER", "gemini-2.5-pro", "CHANGES_REQUESTED" )
        ]

        when:
        BlueprintAttentionSummary summary = ObservabilityPolicy.evaluateBlueprintAttention(
                activeBlueprint,
                [ staleRunning, freshRunning, manualBlocked, waitingOnUser, bouncingTask ],
                events,
                now,
                Duration.ofMinutes( 15 ) )

        then:
        !summary.awaitingBlueprintApproval()
        summary.awaitingUserInputTaskIds() == [ waitingOnUser.id() ]
        summary.staleTaskIds() == [ staleRunning.id() ]
        summary.manualBlockedTaskIds() == [ manualBlocked.id() ]
        summary.reviewLoopTaskIds() == [ bouncingTask.id() ]
        summary.needsHumanCount() == 4
        summary.taskHealth()[ staleRunning.id() ].stale()
        summary.taskHealth()[ staleRunning.id() ].idleSeconds() == 1500L
        !summary.taskHealth()[ freshRunning.id() ].stale()
        summary.taskHealth()[ bouncingTask.id() ].reviewCycles() == 2
        summary.taskHealth()[ bouncingTask.id() ].reviewLoop()
    }

    def "computeModelTelemetry calculates coder first-pass approval rates and reviewer verdict counts"()
    {
        given:
        Task t1 = task( TaskStatus.DONE, BlockedReason.NONE, "c1", "claude-sonnet-4", "r1", "gemini-2.5-pro", T0 )
        Task t2 = task( TaskStatus.DONE, BlockedReason.NONE, "c1", "claude-sonnet-4", "r1", "gemini-2.5-pro", T0 )
        Task t3 = task( TaskStatus.BLOCKED, BlockedReason.MANUAL, "c2", "qwen2.5-coder-32b", null, null, T0 )

        List<TaskEvent> events = [
                event( t1.id(), "r1", "REVIEWER", "gemini-2.5-pro", "APPROVED" ),
                event( t2.id(), "r1", "REVIEWER", "gemini-2.5-pro", "CHANGES_REQUESTED" ),
                event( t2.id(), "r1", "REVIEWER", "gemini-2.5-pro", "APPROVED" ),
                event( t3.id(), "c2", "CODER", "qwen2.5-coder-32b", "BLOCKED_MANUAL" )
        ]

        when:
        List<ModelTelemetry> telemetry = ObservabilityPolicy.computeModelTelemetry( [ t1, t2, t3 ], events )
        Map<String, ModelTelemetry> byModel = telemetry.collectEntries { [ ( it.modelId() ): it ] }

        then:
        byModel[ "claude-sonnet-4" ].tasksCoded() == 2
        byModel[ "claude-sonnet-4" ].tasksApprovedAsCoder() == 2
        byModel[ "claude-sonnet-4" ].changeRequestsReceived() == 1
        byModel[ "claude-sonnet-4" ].firstPassApprovalRatePercent() == 50

        byModel[ "gemini-2.5-pro" ].tasksReviewed() == 2
        byModel[ "gemini-2.5-pro" ].approvalsIssued() == 2
        byModel[ "gemini-2.5-pro" ].changeRequestsIssued() == 1

        byModel[ "qwen2.5-coder-32b" ].tasksCoded() == 1
        byModel[ "qwen2.5-coder-32b" ].manualBlocks() == 1
        byModel[ "qwen2.5-coder-32b" ].firstPassApprovalRatePercent() == null
    }

    def "tracks active coding and review durations across preemption and aggregates per-model averages"()
    {
        given:
        Blueprint activeBlueprint = new Blueprint( BLUEPRINT_ID, PROJ_ID, "Blueprint", "", BlueprintStatus.ACTIVE, 3, true, T0, T0 )
        Task completedTask = task( TaskStatus.DONE, BlockedReason.NONE, "c1", "gemini-4-neon-high", "r1", "claude-opus-5-5-high", T0.plusSeconds( 765 ) )
        Task inProgressTask = task( TaskStatus.IN_PROGRESS, BlockedReason.NONE, "c1", "gemini-4-neon-high", null, null, T0.plusSeconds( 700 ) )

        List<TaskEvent> events = [
                eventAt( completedTask.id(), "c1", "CODER", "gemini-4-neon-high", "CLAIMED_FOR_CODING", T0 ),
                eventAt( completedTask.id(), "orch", "ORCHESTRATOR", "gemini-pro-orchestrator-neon", "PREEMPTED", T0.plusSeconds( 90 ) ),
                eventAt( completedTask.id(), "c1", "CODER", "gemini-4-neon-high", "CLAIMED_FOR_CODING", T0.plusSeconds( 690 ) ),
                eventAt( completedTask.id(), "c1", "CODER", "gemini-4-neon-high", "SUBMITTED_FOR_REVIEW", T0.plusSeconds( 720 ) ),
                eventAt( completedTask.id(), "r1", "REVIEWER", "claude-opus-5-5-high", "CLAIMED_FOR_REVIEW", T0.plusSeconds( 720 ) ),
                eventAt( completedTask.id(), "r1", "REVIEWER", "claude-opus-5-5-high", "APPROVED", T0.plusSeconds( 765 ) ),
                eventAt( inProgressTask.id(), "c1", "CODER", "gemini-4-neon-high", "STARTED", T0.plusSeconds( 700 ) )
        ]

        when:
        BlueprintAttentionSummary attention = ObservabilityPolicy.evaluateBlueprintAttention(
                activeBlueprint,
                [ completedTask, inProgressTask ],
                events,
                T0.plusSeconds( 800 ),
                Duration.ofMinutes( 15 ) )
        Map<String, ModelTelemetry> telemetry = ObservabilityPolicy.computeModelTelemetry( [ completedTask, inProgressTask ], events )
                .collectEntries { [ ( it.modelId() ): it ] }

        then: "completed task excludes the 600s preemption gap from active coding time"
        attention.taskHealth()[ completedTask.id() ].codingSeconds() == 120L
        attention.taskHealth()[ completedTask.id() ].reviewSeconds() == 45L
        attention.taskHealth()[ completedTask.id() ].totalWorkSeconds() == 165L
        attention.taskHealth()[ completedTask.id() ].leadTimeSeconds() == 765L

        and: "in-progress task tracks live elapsed coding time up to now"
        attention.taskHealth()[ inProgressTask.id() ].codingSeconds() == 100L
        attention.taskHealth()[ inProgressTask.id() ].totalWorkSeconds() == 100L

        and: "per-model telemetry reports average coding and review durations"
        telemetry[ "gemini-4-neon-high" ].avgCodingSeconds() == 120L
        telemetry[ "claude-opus-5-5-high" ].avgReviewSeconds() == 45L
    }

    private static TaskEvent eventAt(
            final TaskId taskId,
            final String agentId,
            final String role,
            final String modelId,
            final String eventType,
            final Instant createdAt )
    {
        return new TaskEvent( UUID.randomUUID(), taskId, agentId, role, modelId, eventType, "note", null, "{}", createdAt )
    }

    private static Task task(
            final TaskStatus status,
            final BlockedReason reason,
            final String coderAgent,
            final String coderModel,
            final String reviewerAgent,
            final String reviewerModel,
            final Instant updatedAt )
    {
        TaskId id = TaskId.random()
        return new Task(
                id,
                BLUEPRINT_ID,
                "Task " + id,
                "",
                Priority.ofRank( 0 ),
                status,
                reason,
                50,
                coderAgent,
                coderModel,
                reviewerAgent,
                reviewerModel,
                "",
                TaskEvidence.empty(),
                1,
                T0,
                updatedAt,
                status.isTerminal() ? updatedAt : null )
    }

    private static TaskEvent event(
            final TaskId taskId,
            final String agentId,
            final String role,
            final String modelId,
            final String eventType )
    {
        return new TaskEvent( UUID.randomUUID(), taskId, agentId, role, modelId, eventType, "note", null, "{}", T0 )
    }
}
