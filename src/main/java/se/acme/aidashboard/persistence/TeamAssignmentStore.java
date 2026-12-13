package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamScopeType;

import java.util.List;
import java.util.UUID;

/**
 * Persistence boundary for project-level and plan-override team assignments.
 */
public interface TeamAssignmentStore
{
    /**
     * Lists all assignments belonging to the given scope.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#PLAN}
     * @param scopeId project UUID or plan UUID
     * @return unmodifiable list of {@link TeamAssignment}
     */
    List<TeamAssignment> findByScope( TeamScopeType scopeType, UUID scopeId );

    /**
     * Replaces all assignments for the given scope with {@code assignments}.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#PLAN}
     * @param scopeId project UUID or plan UUID
     * @param assignments new assignments (may be empty to clear a plan override)
     */
    void replaceForScope( TeamScopeType scopeType, UUID scopeId, List<TeamAssignment> assignments );
}
