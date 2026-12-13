package se.acme.aidashboard.domain;

import java.util.Objects;

/**
 * Lightweight per-model performance telemetry computed from project tasks and events.
 *
 * <p>Thread safety: Immutable value object.</p>
 *
 * @param modelId catalog model identifier
 * @param tasksCoded total distinct tasks where this model acted as Coder
 * @param tasksApprovedAsCoder completed ({@code DONE}) tasks implemented by this model
 * @param changeRequestsReceived number of review rejections received on tasks coded by this model
 * @param firstPassApprovalRatePercent percentage of completed tasks approved with zero change requests, or {@code null}
 * @param avgCodingSeconds average active coding duration in seconds across completed tasks coded by this model, or {@code null}
 * @param tasksReviewed total distinct tasks where this model recorded a review verdict
 * @param approvalsIssued total {@code APPROVED} verdicts issued by this model
 * @param changeRequestsIssued total {@code CHANGES_REQUESTED} verdicts issued by this model
 * @param avgReviewSeconds average active review duration in seconds across review verdicts issued by this model, or {@code null}
 * @param manualBlocks total {@code BLOCKED_MANUAL} events logged by this model
 */
public record ModelTelemetry(
        String modelId,
        int tasksCoded,
        int tasksApprovedAsCoder,
        int changeRequestsReceived,
        Integer firstPassApprovalRatePercent,
        Long avgCodingSeconds,
        int tasksReviewed,
        int approvalsIssued,
        int changeRequestsIssued,
        Long avgReviewSeconds,
        int manualBlocks )
{
    public ModelTelemetry
    {
        Objects.requireNonNull( modelId, "modelId must not be null" );
    }
}
