package se.acme.aidashboard.domain;

import java.util.List;
import java.util.Objects;

/**
 * Read-only aggregate view of a blueprint, its effective model team, active priority gate, priority lanes, and
 * human-attention observability indicators.
 *
 * <p>Thread safety: Immutable value object containing unmodifiable lists.</p>
 *
 * @param blueprint blueprint metadata
 * @param effectiveTeam resolved effective model team (project defaults with optional blueprint overrides)
 * @param activePriorityTier label of the highest priority tier with incomplete tasks, or {@code null} if all tasks are terminal
 * @param totalTasks total number of tasks in the blueprint
 * @param completedTasks number of tasks in terminal states ({@code DONE} or {@code CANCELLED})
 * @param completionPercent overall blueprint completion percentage ({@code 0..100})
 * @param tiers ordered list of priority tier lanes ({@code P0..P(N-1)})
 * @param attention computed human-attention alerts and per-task health metrics
 */
public record BlueprintSnapshot(
        Blueprint blueprint,
        TeamConfig effectiveTeam,
        String activePriorityTier,
        int totalTasks,
        int completedTasks,
        int completionPercent,
        List<PriorityTierView> tiers,
        BlueprintAttentionSummary attention )
{
    public BlueprintSnapshot
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        Objects.requireNonNull( effectiveTeam, "effectiveTeam must not be null" );
        tiers = List.copyOf( Objects.requireNonNull( tiers, "tiers must not be null" ) );
        attention = attention == null ? BlueprintAttentionSummary.empty() : attention;
    }

    /**
     * Convenience constructor creating a snapshot with an empty {@link BlueprintAttentionSummary}.
     */
    public BlueprintSnapshot(
            final Blueprint blueprint,
            final TeamConfig effectiveTeam,
            final String activePriorityTier,
            final int totalTasks,
            final int completedTasks,
            final int completionPercent,
            final List<PriorityTierView> tiers )
    {
        this(
                blueprint,
                effectiveTeam,
                activePriorityTier,
                totalTasks,
                completedTasks,
                completionPercent,
                tiers,
                BlueprintAttentionSummary.empty() );
    }
}
