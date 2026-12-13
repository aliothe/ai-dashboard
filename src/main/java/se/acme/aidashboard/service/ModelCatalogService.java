package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.DashboardEvent;
import se.acme.aidashboard.domain.DomainValidationException;
import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.domain.ResourceNotFoundException;
import se.acme.aidashboard.persistence.ModelCatalogStore;
import se.acme.aidashboard.persistence.TransactionBoundary;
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

    /**
     * Input model item submitted by an external agent harness when syncing its available models.
     *
     * @param id unique model identifier
     * @param displayName optional human-readable display name (defaults to {@code id})
     * @param provider optional provider name (defaults to the syncing harness name)
     */
    public record ModelSyncItem( String id, String displayName, String provider )
    {
    }

    /**
     * Summary returned after syncing models from an external harness.
     *
     * @param harnessName name of the harness that synced models
     * @param insertedCount number of newly registered models
     * @param updatedCount number of existing models updated or re-enabled
     * @param disabledCount number of stale harness models disabled
     * @param enabledModels full list of currently enabled models after sync
     */
    public record ModelSyncResult(
            String harnessName,
            int insertedCount,
            int updatedCount,
            int disabledCount,
            List<ModelDefinition> enabledModels )
    {
        public ModelSyncResult
        {
            Objects.requireNonNull( harnessName, "harnessName must not be null" );
            enabledModels = List.copyOf( Objects.requireNonNull( enabledModels, "enabledModels must not be null" ) );
        }
    }

    /**
     * Upserts the list of models currently available in an external harness (for example, Antigravity) into the local
     * model catalog and broadcasts a live SSE update so browser selectors refresh immediately.
     *
     * @param harnessName non-blank harness or source name (for example, {@code "Antigravity"})
     * @param models non-empty list of available models reported by the harness
     * @param disableMissingFromHarness when {@code true}, disables catalog models whose provider matches
     *        {@code harnessName} that are absent from {@code models}
     * @return {@link ModelSyncResult} summarizing the upsert counts and active catalog
     */
    public ModelSyncResult syncAvailableModels(
            final String harnessName,
            final List<ModelSyncItem> models,
            final boolean disableMissingFromHarness )
    {
        return syncAvailableModels( harnessName, models, disableMissingFromHarness, false );
    }

    /**
     * Upserts the list of models currently available in an external harness (for example, Antigravity) into the local
     * model catalog and broadcasts a live SSE update so browser selectors refresh immediately.
     *
     * @param harnessName non-blank harness or source name (for example, {@code "Antigravity"})
     * @param models non-empty list of available models reported by the harness
     * @param disableMissingFromHarness when {@code true}, disables catalog models whose provider matches
     *        {@code harnessName} that are absent from {@code models}
     * @param replaceCatalog when {@code true}, disables all other enabled catalog models (including default
     *        placeholders) not present in {@code models}
     * @return {@link ModelSyncResult} summarizing the upsert counts and active catalog
     */
    public ModelSyncResult syncAvailableModels(
            final String harnessName,
            final List<ModelSyncItem> models,
            final boolean disableMissingFromHarness,
            final boolean replaceCatalog )
    {
        if( harnessName == null || harnessName.isBlank() )
        {
            throw new DomainValidationException( "harnessName must not be blank" );
        }
        if( models == null || models.isEmpty() )
        {
            throw new DomainValidationException( "models list must not be empty" );
        }
        final String cleanHarness = harnessName.trim();
        final Instant now = clock.instant();

        final ModelSyncResult result = transactionBoundary.inTransaction( () ->
        {
            int inserted = 0;
            int updated = 0;
            int disabled = 0;
            final java.util.Set<String> syncedIds = new java.util.HashSet<>();

            for( final ModelSyncItem item : models )
            {
                if( item == null || item.id() == null || item.id().isBlank() )
                {
                    throw new DomainValidationException( "Every synced model must include a non-blank id" );
                }
                final String modelId = item.id().trim();
                final String displayName = ( item.displayName() == null || item.displayName().isBlank() )
                        ? modelId
                        : item.displayName().trim();
                final String provider = ( item.provider() == null || item.provider().isBlank() )
                        ? cleanHarness
                        : item.provider().trim();
                syncedIds.add( modelId );

                final java.util.Optional<ModelDefinition> existing = modelCatalogStore.findById( modelId );
                if( existing.isEmpty() )
                {
                    modelCatalogStore.insert( new ModelDefinition( modelId, displayName, provider, true, now ) );
                    inserted++;
                }
                else
                {
                    final ModelDefinition prev = existing.get();
                    if( !prev.enabled() || !prev.displayName().equals( displayName ) || !prev.provider().equals( provider ) )
                    {
                        modelCatalogStore.update( new ModelDefinition( modelId, displayName, provider, true, prev.createdAt() ) );
                        updated++;
                    }
                }
            }

            if( replaceCatalog || disableMissingFromHarness )
            {
                for( final ModelDefinition existing : modelCatalogStore.findAll( true ) )
                {
                    final boolean matchesScope = replaceCatalog
                            || existing.provider().equalsIgnoreCase( cleanHarness );
                    if( existing.enabled() && matchesScope && !syncedIds.contains( existing.id() ) )
                    {
                        modelCatalogStore.update( new ModelDefinition(
                                existing.id(), existing.displayName(), existing.provider(), false, existing.createdAt() ) );
                        disabled++;
                    }
                }
            }

            final List<ModelDefinition> enabledModels = modelCatalogStore.findAll( false );
            return new ModelSyncResult( cleanHarness, inserted, updated, disabled, enabledModels );
        } );

        eventPublisher.publish( DashboardEvent.of(
                "model.updated",
                null,
                null,
                null,
                "Synced " + models.size() + " models from " + cleanHarness
                        + " (+" + result.insertedCount() + " new, " + result.updatedCount() + " updated"
                        + ( result.disabledCount() > 0 ? ", " + result.disabledCount() + " disabled" : "" ) + ")",
                now ) );
        return result;
    }
}
