package com.aidashboard.persistence;

import com.aidashboard.domain.OverviewPlan;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for overview plans belonging to projects.
 */
public interface PlanStore
{
    /**
     * Lists all overview plans belonging to {@code projectId}, ordered with the default plan first then creation time.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @return unmodifiable list of {@link OverviewPlan}
     */
    List<OverviewPlan> findByProjectId( String projectId );

    /**
     * Finds an overview plan by its identifier.
     *
     * @param planId plan identifier; must not be {@code null}
     * @return matching plan if present
     */
    Optional<OverviewPlan> findById( String planId );

    /**
     * Persists a new overview plan.
     *
     * @param plan plan to insert; must not be {@code null}
     */
    void insert( OverviewPlan plan );

    /**
     * Updates an existing overview plan.
     *
     * @param plan updated plan; must not be {@code null}
     * @return {@code true} if a row was updated
     */
    boolean update( OverviewPlan plan );
}
