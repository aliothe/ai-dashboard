package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.Project;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.ProjectStatus;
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
 * SQLite JDBC implementation of {@link ProjectStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcProjectStore implements ProjectStore
{
    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcProjectStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<Project> findAll()
    {
        final String sql = "SELECT id, name, description, status, created_at, updated_at FROM project ORDER BY created_at, id";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql );
             ResultSet rs = stmt.executeQuery() )
        {
            final List<Project> projects = new ArrayList<>();
            while( rs.next() )
            {
                projects.add( mapRow( rs ) );
            }
            return List.copyOf( projects );
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list projects", e );
        }
    }

    @Override
    public Optional<Project> findById( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT id, name, description, status, created_at, updated_at FROM project WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId.toString() );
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
            throw new PersistenceException( "Failed to load project: " + projectId, e );
        }
    }

    @Override
    public void insert( final Project project )
    {
        Objects.requireNonNull( project, "project must not be null" );
        final String sql = "INSERT INTO project (id, name, description, status, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, project.id().toString() );
            stmt.setString( 2, project.name() );
            stmt.setString( 3, project.description() );
            stmt.setString( 4, project.status().name() );
            stmt.setString( 5, project.createdAt().toString() );
            stmt.setString( 6, project.updatedAt().toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert project: " + project.id(), e );
        }
    }

    @Override
    public boolean update( final Project project )
    {
        Objects.requireNonNull( project, "project must not be null" );
        final String sql = "UPDATE project SET name = ?, description = ?, status = ?, updated_at = ? WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, project.name() );
            stmt.setString( 2, project.description() );
            stmt.setString( 3, project.status().name() );
            stmt.setString( 4, project.updatedAt().toString() );
            stmt.setString( 5, project.id().toString() );
            return stmt.executeUpdate() > 0;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to update project: " + project.id(), e );
        }
    }

    private static Project mapRow( final ResultSet rs ) throws SQLException
    {
        return new Project(
                ProjectId.parse( rs.getString( "id" ) ),
                rs.getString( "name" ),
                rs.getString( "description" ),
                ProjectStatus.valueOf( rs.getString( "status" ) ),
                Instant.parse( rs.getString( "created_at" ) ),
                Instant.parse( rs.getString( "updated_at" ) ) );
    }
}
