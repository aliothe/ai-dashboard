package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.ProjectId;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for blueprints belonging to projects.
 */
public interface BlueprintStore
{
    /**
     * Lists all blueprints belonging to {@code projectId}, ordered with the default blueprint first then creation time.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @return unmodifiable list of {@link Blueprint}
     */
    List<Blueprint> findByProjectId( ProjectId projectId );

    /**
     * Finds a blueprint by its identifier.
     *
     * @param blueprintId blueprint identifier; must not be {@code null}
     * @return matching blueprint if present
     */
    Optional<Blueprint> findById( BlueprintId blueprintId );

    /**
     * Persists a new blueprint.
     *
     * @param blueprint blueprint to insert; must not be {@code null}
     */
    void insert( Blueprint blueprint );

    /**
     * Updates an existing blueprint, including its {@code defaultBlueprint} flag.
     *
     * @param blueprint updated blueprint; must not be {@code null}
     * @return {@code true} if a row was updated
     */
    boolean update( Blueprint blueprint );

    /**
     * Clears the default flag on any currently default blueprint belonging to {@code projectId}.
     *
     * @param projectId owning project identifier; must not be {@code null}
     * @param updatedAt update timestamp in UTC; must not be {@code null}
     */
    void clearDefaultForProject( ProjectId projectId, Instant updatedAt );
}
