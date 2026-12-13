package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.ModelDefinition;

import java.util.List;
import java.util.Optional;

/**
 * Persistence boundary for the local catalog of selectable AI models.
 */
public interface ModelCatalogStore
{
    /**
     * Returns all models ordered by provider then display name.
     *
     * @param includeDisabled when {@code false}, returns only enabled models
     * @return unmodifiable list of {@link ModelDefinition}
     */
    List<ModelDefinition> findAll( boolean includeDisabled );

    /**
     * Finds a model by its unique identifier.
     *
     * @param modelId model identifier; must not be {@code null}
     * @return matching model if present
     */
    Optional<ModelDefinition> findById( String modelId );

    /**
     * Inserts a new model into the catalog.
     *
     * @param model immutable model definition; must not be {@code null}
     */
    void insert( ModelDefinition model );

    /**
     * Updates the display name, provider, and enabled state of an existing model.
     *
     * @param model updated model definition; must not be {@code null}
     * @return {@code true} if a row was updated
     */
    boolean update( ModelDefinition model );
}
