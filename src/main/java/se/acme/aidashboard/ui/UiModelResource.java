package se.acme.aidashboard.ui;

import se.acme.aidashboard.domain.ModelDefinition;
import se.acme.aidashboard.service.ModelCatalogService;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.PATCH;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;

import java.util.List;
import java.util.Objects;

/**
 * Minimal browser UI endpoints for managing the local AI model catalog.
 *
 * <p>Thread safety: Stateless and thread-safe.</p>
 */
@OperatorEndpoint
@Path( "/ui/api/models" )
@Produces( MediaType.APPLICATION_JSON )
@Consumes( MediaType.APPLICATION_JSON )
public final class UiModelResource
{
    private final ModelCatalogService modelCatalogService;

    /**
     * Creates a new {@link UiModelResource}.
     *
     * @param modelCatalogService model catalog service; must not be {@code null}
     */
    @Inject
    public UiModelResource( final ModelCatalogService modelCatalogService )
    {
        this.modelCatalogService = Objects.requireNonNull( modelCatalogService, "modelCatalogService must not be null" );
    }

    @GET
    public List<ModelDefinition> listModels(
            @QueryParam( "includeDisabled" ) @DefaultValue( "true" ) final boolean includeDisabled )
    {
        return modelCatalogService.listModels( includeDisabled );
    }

    @POST
    public ModelDefinition registerModel( final UiRequests.RegisterModelRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return modelCatalogService.registerModel( request.id(), request.displayName(), request.provider() );
    }

    @PATCH
    @Path( "/{modelId}" )
    public ModelDefinition updateModel(
            @PathParam( "modelId" ) final String modelId,
            final UiRequests.UpdateModelRequest request )
    {
        Objects.requireNonNull( request, "request must not be null" );
        return modelCatalogService.updateModel( modelId, request.displayName(), request.provider(), request.enabled() );
    }
}
