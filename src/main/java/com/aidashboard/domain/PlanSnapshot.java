package com.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Read-only aggregate view of an overview plan, its effective model team, active priority gate, and priority lanes.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable lists.</p>
 *
 * @param plan overview plan metadata
 * @param effectiveTeam resolved effective model team (project defaults with optional plan overrides)
 * @param activePriorityTier label of the highest priority tier with incomplete tasks, or {@code null} if all tasks are terminal
 * @param totalTasks total number of tasks in the plan
 * @param completedTasks number of tasks in terminal states ({@code DONE} or {@code CANCELLED})
 * @param completionPercent overall plan completion percentage ({@code 0..100})
 * @param tiers ordered list of priority tier lanes ({@code P0..P(N-1)})
 */
public record PlanSnapshot(
        OverviewPlan plan,
        TeamConfig effectiveTeam,
        String activePriorityTier,
        int totalTasks,
        int completedTasks,
        int completionPercent,
        List<PriorityTierView> tiers )
{
    public PlanSnapshot
    {
        Objects.requireNonNull( plan, "plan must not be null" );
        Objects.requireNonNull( effectiveTeam, "effectiveTeam must not be null" );
        tiers = List.copyOf( Objects.requireNonNull( tiers, "tiers must not be null" ) );
    }
}
