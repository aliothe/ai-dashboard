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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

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
                    existing.createdAt(),
                    existing.harnessName(), existing.sourceId(), existing.nativeId() );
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
     * @param harnessName non-blank harness name
     * @param models non-empty list of available models reported by the harness
     * @param disableMissingFromHarness whether to disable missing models from the default source
     * @return the changes and current catalog
     */
    public ModelSyncResult syncAvailableModels(
            final String harnessName,
            final List<ModelSyncItem> models,
            final boolean disableMissingFromHarness )
    {
        return syncAvailableModels( harnessName, null, models, disableMissingFromHarness );
    }

    /**
     * Updates models from one successful discovery snapshot.
     *
     * @param harnessName non-blank harness name
     * @param sourceId stable source identifier within the harness, or {@code null} to use the harness name
     * @param models non-empty list of models reported by the source
     * @param disableMissingFromSource whether to disable missing models from this source
     * @return the changes and current catalog
     */
    public ModelSyncResult syncAvailableModels(
            final String harnessName,
            final String sourceId,
            final List<ModelSyncItem> models,
            final boolean disableMissingFromSource )
    {
        if( harnessName == null || harnessName.isBlank() || sourceId != null && sourceId.isBlank() )
        {
            throw new DomainValidationException( "Harness name and supplied source ID must not be blank" );
        }
        final String cleanHarness = harnessName.strip();
        final String harnessKey = cleanHarness.toLowerCase( Locale.ROOT );
        final String sourceKey = sourceId == null ? harnessKey : sourceId.strip();
        final Map<String, ModelSyncItem> snapshot = validateSnapshot( models );
        final Instant now = clock.instant();
        final ModelSyncResult result = transactionBoundary.inTransaction( () ->
                applySnapshot( harnessKey, sourceKey, cleanHarness, snapshot, disableMissingFromSource, now ) );

        eventPublisher.publish( DashboardEvent.of(
                "model.updated",
                null,
                null,
                null,
                "Synced " + snapshot.size() + " models from " + cleanHarness + " (" + sourceKey + ")"
                        + " (+" + result.insertedCount() + " new, " + result.updatedCount() + " updated"
                        + ( result.disabledCount() > 0 ? ", " + result.disabledCount() + " disabled" : "" ) + ")",
                now ) );
        return result;
    }
    private static Map<String, ModelSyncItem> validateSnapshot( final List<ModelSyncItem> models )
    {
        if( models == null || models.isEmpty() )
        {
            throw new DomainValidationException( "models list must not be empty" );
        }
        final Map<String, ModelSyncItem> snapshot = new LinkedHashMap<>();
        for( final ModelSyncItem item : models )
        {
            if( item == null || item.id() == null || item.id().isBlank() )
            {
                throw new DomainValidationException( "Every synced model must include a non-blank id" );
            }
            if( snapshot.putIfAbsent( item.id().strip(), item ) != null )
            {
                throw new DomainValidationException( "Duplicate native model identifier: " + item.id().strip() );
            }
        }
        return snapshot;
    }

    private ModelSyncResult applySnapshot(
            final String harnessKey,
            final String sourceKey,
            final String cleanHarness,
            final Map<String, ModelSyncItem> snapshot,
            final boolean disableMissing,
            final Instant now )
    {
        final Set<String> occupiedIds = new HashSet<>();
        final Map<String, ModelDefinition> scopedModels = new HashMap<>();
        for( final ModelDefinition model : modelCatalogStore.findAll( true ) )
        {
            occupiedIds.add( model.id() );
            if( harnessKey.equals( model.harnessName() ) && sourceKey.equals( model.sourceId() ) )
            {
                scopedModels.put( model.nativeId(), model );
            }
        }

        int inserted = 0;
        int updated = 0;
        int disabled = 0;
        for( final Map.Entry<String, ModelSyncItem> entry : snapshot.entrySet() )
        {
            final String nativeId = entry.getKey();
            final ModelSyncItem item = entry.getValue();
            final ModelDefinition existing = scopedModels.get( nativeId );
            final String displayName = item.displayName() == null || item.displayName().isBlank()
                    ? nativeId : item.displayName().strip();
            final String provider = item.provider() == null || item.provider().isBlank()
                    ? cleanHarness : item.provider().strip();
            if( existing == null )
            {
                final String id = allocateId( occupiedIds, harnessKey, sourceKey, nativeId );
                modelCatalogStore.insert( new ModelDefinition(
                        id, displayName, provider, true, now, harnessKey, sourceKey, nativeId ) );
                inserted++;
            }
            else
            {
                final ModelDefinition current = new ModelDefinition(
                        existing.id(), displayName, provider, true, existing.createdAt(),
                        harnessKey, sourceKey, nativeId );
                if( !current.equals( existing ) )
                {
                    modelCatalogStore.update( current );
                    updated++;
                }
            }
        }
        if( disableMissing )
        {
            for( final ModelDefinition existing : scopedModels.values() )
            {
                if( existing.enabled() && !snapshot.containsKey( existing.nativeId() ) )
                {
                    modelCatalogStore.update( new ModelDefinition(
                            existing.id(), existing.displayName(), existing.provider(), false,
                            existing.createdAt(), harnessKey, sourceKey, existing.nativeId() ) );
                    disabled++;
                }
            }
        }
        return new ModelSyncResult( cleanHarness, inserted, updated, disabled, modelCatalogStore.findAll( false ) );
    }

    private static String allocateId(
            final Set<String> occupiedIds, final String harnessName, final String sourceId, final String nativeId )
    {
        if( occupiedIds.add( nativeId ) )
        {
            return nativeId;
        }
        final String base = harnessName + ":" + sourceId + ":" + nativeId;
        String candidate = base;
        for( int suffix = 2; !occupiedIds.add( candidate ); suffix++ )
        {
            candidate = base + ":" + suffix;
        }
        return candidate;
    }
}
