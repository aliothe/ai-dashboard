package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.TeamAssignment;
import se.acme.aidashboard.domain.TeamScopeType;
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
import java.util.UUID;

/**
 * SQLite JDBC implementation of {@link TeamAssignmentStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcTeamAssignmentStore implements TeamAssignmentStore
{
    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcTeamAssignmentStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<TeamAssignment> findByScope( final TeamScopeType scopeType, final UUID scopeId )
    {
        Objects.requireNonNull( scopeType, "scopeType must not be null" );
        Objects.requireNonNull( scopeId, "scopeId must not be null" );
        final String sql = "SELECT id, scope_type, scope_id, role, model_id, created_at "
                + "FROM team_assignment WHERE scope_type = ? AND scope_id = ? ORDER BY role ASC, model_id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, scopeType.name() );
            stmt.setString( 2, scopeId.toString() );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<TeamAssignment> results = new ArrayList<>();
                while( rs.next() )
                {
                    results.add( new TeamAssignment(
                            UUID.fromString( rs.getString( "id" ) ),
                            TeamScopeType.valueOf( rs.getString( "scope_type" ) ),
                            UUID.fromString( rs.getString( "scope_id" ) ),
                            AgentRole.valueOf( rs.getString( "role" ) ),
                            rs.getString( "model_id" ),
                            Instant.parse( rs.getString( "created_at" ) ) ) );
                }
                return List.copyOf( results );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to load team assignments for " + scopeType + ":" + scopeId, e );
        }
    }

    @Override
    public void replaceForScope(
            final TeamScopeType scopeType,
            final UUID scopeId,
            final List<TeamAssignment> assignments )
    {
        Objects.requireNonNull( scopeType, "scopeType must not be null" );
        Objects.requireNonNull( scopeId, "scopeId must not be null" );
        Objects.requireNonNull( assignments, "assignments must not be null" );

        final String deleteSql = "DELETE FROM team_assignment WHERE scope_type = ? AND scope_id = ?";
        final String insertSql = "INSERT INTO team_assignment (id, scope_type, scope_id, role, model_id, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection() )
        {
            try( PreparedStatement deleteStmt = conn.prepareStatement( deleteSql ) )
            {
                deleteStmt.setString( 1, scopeType.name() );
                deleteStmt.setString( 2, scopeId.toString() );
                deleteStmt.executeUpdate();
            }
            if( !assignments.isEmpty() )
            {
                try( PreparedStatement insertStmt = conn.prepareStatement( insertSql ) )
                {
                    for( final TeamAssignment assignment : assignments )
                    {
                        insertStmt.setString( 1, assignment.id().toString() );
                        insertStmt.setString( 2, scopeType.name() );
                        insertStmt.setString( 3, scopeId.toString() );
                        insertStmt.setString( 4, assignment.role().name() );
                        insertStmt.setString( 5, assignment.modelId() );
                        insertStmt.setString( 6, assignment.createdAt().toString() );
                        insertStmt.addBatch();
                    }
                    insertStmt.executeBatch();
                }
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to replace team assignments for " + scopeType + ":" + scopeId, e );
        }
    }
}
