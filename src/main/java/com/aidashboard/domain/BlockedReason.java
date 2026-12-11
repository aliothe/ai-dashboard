package com.aidashboard.domain;

/**
 * Explains why a task is currently in the {@link TaskStatus#BLOCKED} state.
 */
public enum BlockedReason
{
    NONE,
    PREEMPTED_BY_HIGHER_PRIORITY,
    MANUAL
}
