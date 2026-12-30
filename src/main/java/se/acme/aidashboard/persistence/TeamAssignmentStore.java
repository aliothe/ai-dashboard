package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamScopeType;

import java.util.List;
import java.util.UUID;

/**
 * Persistence boundary for project-level and blueprint-override team assignments.
 */
public interface TeamAssignmentStore
{
    /**
     * Lists all assignments belonging to the given scope.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#BLUEPRINT}
     * @param scopeId project UUID or blueprint UUID
     * @return unmodifiable list of {@link TeamAssignment}
     */
    List<TeamAssignment> findByScope( TeamScopeType scopeType, UUID scopeId );

    /**
     * Replaces all assignments for the given scope with {@code assignments}.
     *
     * @param scopeType {@link TeamScopeType#PROJECT} or {@link TeamScopeType#BLUEPRINT}
     * @param scopeId project UUID or blueprint UUID
     * @param assignments new assignments (may be empty to clear a blueprint override)
     */
    void replaceForScope( TeamScopeType scopeType, UUID scopeId, List<TeamAssignment> assignments );
}
