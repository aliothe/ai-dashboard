package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.ModelDefinition;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * SQLite JDBC implementation of {@link ModelCatalogStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcModelCatalogStore implements ModelCatalogStore
{
    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcModelCatalogStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<ModelDefinition> findAll( final boolean includeDisabled )
    {
        final String sql = includeDisabled
                ? "SELECT id, display_name, provider, enabled, created_at, harness_name, source_id, native_id FROM model_catalog ORDER BY provider, display_name"
                : "SELECT id, display_name, provider, enabled, created_at, harness_name, source_id, native_id FROM model_catalog WHERE enabled = 1 ORDER BY provider, display_name";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql );
             ResultSet rs = stmt.executeQuery() )
        {
            final List<ModelDefinition> models = new ArrayList<>();
            while( rs.next() )
            {
                models.add( mapRow( rs ) );
            }
            return List.copyOf( models );
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list model catalog", e );
        }
    }

    @Override
    public Optional<ModelDefinition> findById( final String modelId )
    {
        Objects.requireNonNull( modelId, "modelId must not be null" );
        final String sql = "SELECT id, display_name, provider, enabled, created_at, harness_name, source_id, native_id FROM model_catalog WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, modelId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                if( rs.next() )
                {
                    return Optional.of( mapRow( rs ) );
                }
                return Optional.empty();
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to load model: " + modelId, e );
        }
    }

    @Override
    public void insert( final ModelDefinition model )
    {
        Objects.requireNonNull( model, "model must not be null" );
        final String sql = "INSERT INTO model_catalog (id, display_name, provider, enabled, created_at, harness_name, source_id, native_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, model.id() );
            stmt.setString( 2, model.displayName() );
            stmt.setString( 3, model.provider() );
            stmt.setInt( 4, model.enabled() ? 1 : 0 );
            stmt.setString( 5, model.createdAt().toString() );
            stmt.setString( 6, model.harnessName() );
            stmt.setString( 7, model.sourceId() );
            stmt.setString( 8, model.nativeId() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert model: " + model.id(), e );
        }
    }

    @Override
    public boolean update( final ModelDefinition model )
    {
        Objects.requireNonNull( model, "model must not be null" );
        final String sql = "UPDATE model_catalog SET display_name = ?, provider = ?, enabled = ? WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, model.displayName() );
            stmt.setString( 2, model.provider() );
            stmt.setInt( 3, model.enabled() ? 1 : 0 );
            stmt.setString( 4, model.id() );
            return stmt.executeUpdate() > 0;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to update model: " + model.id(), e );
        }
    }

    private static ModelDefinition mapRow( final ResultSet rs ) throws SQLException
    {
        return new ModelDefinition(
                rs.getString( "id" ),
                rs.getString( "display_name" ),
                rs.getString( "provider" ),
                rs.getInt( "enabled" ) == 1,
                Instant.parse( rs.getString( "created_at" ) ),
                rs.getString( "harness_name" ),
                rs.getString( "source_id" ),
                rs.getString( "native_id" ) );
    }
}
