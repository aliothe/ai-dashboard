package se.acme.aidashboard.domain;

/**
 * Represents the lifecycle status of a blueprint inside a project.
 */
public enum BlueprintStatus
{
    /** Initial planning state where the Orchestrator and human prepare tasks before Coders begin claiming work. */
    DRAFT,
    /** Approved active execution state where Coders and Reviewers may claim and complete tasks under priority gating. */
    ACTIVE,
    /** Temporarily paused by a human; prevents new agent claims or progress until resumed. */
    PAUSED,
    /** All blueprint work is finished. */
    COMPLETED,
    /** Historical archived blueprint hidden from default active navigation. */
    ARCHIVED;

    /**
     * Returns {@code true} if AI Coders and Reviewers are permitted to claim, progress, or review tasks on this blueprint.
     *
     * @return {@code true} only when status is {@link #ACTIVE}
     */
    public boolean allowsAgentExecution()
    {
        return this == ACTIVE;
    }

    /**
     * Returns {@code true} if the Orchestrator or human may still add or edit tasks on this blueprint.
     *
     * @return {@code true} for {@link #DRAFT}, {@link #ACTIVE}, or {@link #PAUSED}
     */
    public boolean allowsPlanningChanges()
    {
        return this == DRAFT || this == ACTIVE || this == PAUSED;
    }
}
