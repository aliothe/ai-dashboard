package com.aidashboard.domain;

/**
 * Represents the lifecycle state of a task within an overview plan.
 */
public enum TaskStatus
{
    TODO,
    IN_PROGRESS,
    IN_REVIEW,
    BLOCKED,
    DONE,
    CANCELLED;

    /**
     * Returns {@code true} if this status satisfies the priority gate for lower-priority tiers.
     *
     * @return {@code true} for {@link #DONE} or {@link #CANCELLED}
     */
    public boolean isTerminal()
    {
        return this == DONE || this == CANCELLED;
    }
}
