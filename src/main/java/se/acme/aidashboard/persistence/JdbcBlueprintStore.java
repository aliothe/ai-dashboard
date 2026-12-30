package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.Blueprint;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.BlueprintStatus;
import se.acme.aidashboard.domain.ProjectId;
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
 * SQLite JDBC implementation of {@link BlueprintStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcBlueprintStore implements BlueprintStore
{
    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcBlueprintStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<Blueprint> findByProjectId( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT id, project_id, title, summary_markdown, status, priority_levels, is_default, "
                + "created_at, updated_at FROM blueprint WHERE project_id = ? "
                + "ORDER BY is_default DESC, created_at, id";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId.toString() );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<Blueprint> blueprints = new ArrayList<>();
                while( rs.next() )
                {
                    blueprints.add( mapRow( rs ) );
                }
                return List.copyOf( blueprints );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list blueprints for project: " + projectId, e );
        }
    }

    @Override
    public Optional<Blueprint> findById( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final String sql = "SELECT id, project_id, title, summary_markdown, status, priority_levels, is_default, "
                + "created_at, updated_at FROM blueprint WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprintId.toString() );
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
            throw new PersistenceException( "Failed to load blueprint: " + blueprintId, e );
        }
    }

    @Override
    public void insert( final Blueprint blueprint )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        final String sql = "INSERT INTO blueprint (id, project_id, title, summary_markdown, status, priority_levels, "
                + "is_default, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprint.id().toString() );
            stmt.setString( 2, blueprint.projectId().toString() );
            stmt.setString( 3, blueprint.title() );
            stmt.setString( 4, blueprint.summaryMarkdown() );
            stmt.setString( 5, blueprint.status().name() );
            stmt.setInt( 6, blueprint.priorityLevels() );
            stmt.setInt( 7, blueprint.defaultBlueprint() ? 1 : 0 );
            stmt.setString( 8, blueprint.createdAt().toString() );
            stmt.setString( 9, blueprint.updatedAt().toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert blueprint: " + blueprint.id(), e );
        }
    }

    @Override
    public boolean update( final Blueprint blueprint )
    {
        Objects.requireNonNull( blueprint, "blueprint must not be null" );
        final String sql = "UPDATE blueprint SET title = ?, summary_markdown = ?, status = ?, priority_levels = ?, "
                + "is_default = ?, updated_at = ? WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprint.title() );
            stmt.setString( 2, blueprint.summaryMarkdown() );
            stmt.setString( 3, blueprint.status().name() );
            stmt.setInt( 4, blueprint.priorityLevels() );
            stmt.setInt( 5, blueprint.defaultBlueprint() ? 1 : 0 );
            stmt.setString( 6, blueprint.updatedAt().toString() );
            stmt.setString( 7, blueprint.id().toString() );
            return stmt.executeUpdate() > 0;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to update blueprint: " + blueprint.id(), e );
        }
    }

    @Override
    public void clearDefaultForProject( final ProjectId projectId, final Instant updatedAt )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        Objects.requireNonNull( updatedAt, "updatedAt must not be null" );
        final String sql = "UPDATE blueprint SET is_default = 0, updated_at = ? WHERE project_id = ? AND is_default = 1";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, updatedAt.toString() );
            stmt.setString( 2, projectId.toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to clear default blueprint for project: " + projectId, e );
        }
    }

    private static Blueprint mapRow( final ResultSet rs ) throws SQLException
    {
        return new Blueprint(
                BlueprintId.parse( rs.getString( "id" ) ),
                ProjectId.parse( rs.getString( "project_id" ) ),
                rs.getString( "title" ),
                rs.getString( "summary_markdown" ),
                BlueprintStatus.valueOf( rs.getString( "status" ) ),
                rs.getInt( "priority_levels" ),
                rs.getInt( "is_default" ) == 1,
                Instant.parse( rs.getString( "created_at" ) ),
                Instant.parse( rs.getString( "updated_at" ) ) );
    }
}
