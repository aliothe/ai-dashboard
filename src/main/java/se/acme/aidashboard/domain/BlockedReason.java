package se.acme.aidashboard.domain;

/**
 * Explains why a task is currently in the {@link TaskStatus#BLOCKED} state.
 */
public enum BlockedReason
{
    NONE,
    PREEMPTED_BY_HIGHER_PRIORITY,
    MANUAL,
    AWAITING_USER_INPUT;

    /**
     * Returns {@code true} when this blocker requires human action or input rather than automatic priority-tier
     * unblocking.
     *
     * @return {@code true} for {@link #MANUAL} and {@link #AWAITING_USER_INPUT}
     */
    public boolean requiresHumanAttention()
    {
        return this == MANUAL || this == AWAITING_USER_INPUT;
    }
}
