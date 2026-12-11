package com.aidashboard.persistence;

import com.aidashboard.domain.TeamAssignment;
import com.aidashboard.domain.TeamScopeType;

import java.util.List;

/**
 * Persistence boundary for project-level and plan-override team assignments.
 */
public interface TeamAssignmentStore
{
    /**
     * Lists all assignments belonging to the given scope.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#PLAN}
     * @param scopeId project ID or plan ID
     * @return unmodifiable list of {@link TeamAssignment}
     */
    List<TeamAssignment> findByScope( TeamScopeType scopeType, String scopeId );

    /**
     * Replaces all assignments for the given scope with {@code assignments}.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#PLAN}
     * @param scopeId project ID or plan ID
     * @param assignments new assignments (may be empty to clear a plan override)
     */
    void replaceForScope( TeamScopeType scopeType, String scopeId, List<TeamAssignment> assignments );
}
