package com.aidashboard.service;

import com.aidashboard.domain.DashboardEvent;
import com.aidashboard.domain.DomainValidationException;
import com.aidashboard.domain.ModelDefinition;
import com.aidashboard.domain.ResourceNotFoundException;
import com.aidashboard.persistence.ModelCatalogStore;
import com.aidashboard.persistence.TransactionBoundary;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Manages the local catalog of selectable AI models.
 *
 * <p>Thread safety: Stateless and thread-safe when collaborators are thread-safe.</p>
 */
@Singleton
public final class ModelCatalogService
{
    private final ModelCatalogStore modelCatalogStore;
    private final TransactionBoundary transactionBoundary;
    private final DashboardEventPublisher eventPublisher;
    private final Clock clock;

    /**
     * Creates a new {@link ModelCatalogService}.
     *
     * @param modelCatalogStore catalog persistence store; must not be {@code null}
     * @param transactionBoundary transaction boundary; must not be {@code null}
     * @param eventPublisher live event publisher; must not be {@code null}
     * @param clock UTC clock; must not be {@code null}
     */
    @Inject
    public ModelCatalogService(
            final ModelCatalogStore modelCatalogStore,
            final TransactionBoundary transactionBoundary,
            final DashboardEventPublisher eventPublisher,
            final Clock clock )
    {
        this.modelCatalogStore = Objects.requireNonNull( modelCatalogStore, "modelCatalogStore must not be null" );
        this.transactionBoundary = Objects.requireNonNull( transactionBoundary, "transactionBoundary must not be null" );
        this.eventPublisher = Objects.requireNonNull( eventPublisher, "eventPublisher must not be null" );
        this.clock = Objects.requireNonNull( clock, "clock must not be null" );
    }

    /**
     * Lists models from the catalog.
     *
     * @param includeDisabled when {@code false}, excludes disabled models
     * @return unmodifiable list of {@link ModelDefinition}
     */
    public List<ModelDefinition> listModels( final boolean includeDisabled )
    {
        return modelCatalogStore.findAll( includeDisabled );
    }

    /**
     * Registers a new enabled model in the local catalog.
     *
     * @param id unique model identifier
     * @param displayName human-readable label
     * @param provider model provider or runtime
     * @return the persisted {@link ModelDefinition}
     * @throws DomainValidationException if {@code id} already exists or any field is blank
     */
    public ModelDefinition registerModel( final String id, final String displayName, final String provider )
    {
        final Instant now = clock.instant();
        final ModelDefinition candidate = new ModelDefinition( id, displayName, provider, true, now );
        final ModelDefinition saved = transactionBoundary.inTransaction( () ->
        {
            if( modelCatalogStore.findById( candidate.id() ).isPresent() )
            {
                throw new DomainValidationException( "Model already exists: " + candidate.id() );
            }
            modelCatalogStore.insert( candidate );
            return candidate;
        } );
        eventPublisher.publish( DashboardEvent.of(
                "model.updated",
                null,
                null,
                null,
                "Registered model " + saved.displayName() + " (" + saved.id() + ")",
                now ) );
        return saved;
    }

    /**
     * Updates an existing model's display name, provider, or enabled state.
     *
     * @param id model identifier; must not be {@code null}
     * @param displayName optional new display name (retains existing value if {@code null})
     * @param provider optional new provider (retains existing value if {@code null})
     * @param enabled optional new enabled flag (retains existing value if {@code null})
     * @return the updated {@link ModelDefinition}
     * @throws ResourceNotFoundException if {@code id} does not exist
     */
    public ModelDefinition updateModel(
            final String id,
            final String displayName,
            final String provider,
            final Boolean enabled )
    {
        Objects.requireNonNull( id, "id must not be null" );
        final Instant now = clock.instant();
        final ModelDefinition updated = transactionBoundary.inTransaction( () ->
        {
            final ModelDefinition existing = modelCatalogStore.findById( id.trim() )
                    .orElseThrow( () -> ResourceNotFoundException.of( "Model", id ) );
            final ModelDefinition next = new ModelDefinition(
                    existing.id(),
                    displayName != null ? displayName : existing.displayName(),
                    provider != null ? provider : existing.provider(),
                    enabled != null ? enabled : existing.enabled(),
                    existing.createdAt() );
            modelCatalogStore.update( next );
            return next;
        } );
        eventPublisher.publish( DashboardEvent.of(
                "model.updated",
                null,
                null,
                null,
                "Updated model " + updated.displayName() + " (enabled=" + updated.enabled() + ")",
                now ) );
        return updated;
    }
}
