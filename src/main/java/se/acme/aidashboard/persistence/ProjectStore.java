package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.Project;
import se.acme.aidashboard.domain.ProjectId;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for top-level projects.
 */
public interface ProjectStore
{
    /**
     * Lists all projects ordered by creation timestamp ascending.
     *
     * @return unmodifiable list of {@link Project}
     */
    List<Project> findAll();

    /**
     * Finds a project by its identifier.
     *
     * @param projectId project identifier; must not be {@code null}
     * @return matching project if present
     */
    Optional<Project> findById( ProjectId projectId );

    /**
     * Persists a new project.
     *
     * @param project project to insert; must not be {@code null}
     */
    void insert( Project project );

    /**
     * Updates an existing project's name, description, status, and update timestamp.
     *
     * @param project updated project; must not be {@code null}
     * @return {@code true} if a row was updated
     */
    boolean update( Project project );
}
