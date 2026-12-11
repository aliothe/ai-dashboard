package com.aidashboard.persistence;

import com.aidashboard.domain.OverviewPlan;
import com.aidashboard.domain.PlanStatus;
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
 * SQLite JDBC implementation of {@link PlanStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcPlanStore implements PlanStore
{
    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcPlanStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<OverviewPlan> findByProjectId( final String projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT id, project_id, title, summary_markdown, status, priority_levels, is_default, "
                + "created_at, updated_at FROM overview_plan WHERE project_id = ? "
                + "ORDER BY is_default DESC, created_at, id";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<OverviewPlan> plans = new ArrayList<>();
                while( rs.next() )
                {
                    plans.add( mapRow( rs ) );
                }
                return List.copyOf( plans );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list plans for project: " + projectId, e );
        }
    }

    @Override
    public Optional<OverviewPlan> findById( final String planId )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final String sql = "SELECT id, project_id, title, summary_markdown, status, priority_levels, is_default, "
                + "created_at, updated_at FROM overview_plan WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, planId );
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
            throw new PersistenceException( "Failed to load plan: " + planId, e );
        }
    }

    @Override
    public void insert( final OverviewPlan plan )
    {
        Objects.requireNonNull( plan, "plan must not be null" );
        final String sql = "INSERT INTO overview_plan (id, project_id, title, summary_markdown, status, priority_levels, "
                + "is_default, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, plan.id() );
            stmt.setString( 2, plan.projectId() );
            stmt.setString( 3, plan.title() );
            stmt.setString( 4, plan.summaryMarkdown() );
            stmt.setString( 5, plan.status().name() );
            stmt.setInt( 6, plan.priorityLevels() );
            stmt.setInt( 7, plan.defaultPlan() ? 1 : 0 );
            stmt.setString( 8, plan.createdAt().toString() );
            stmt.setString( 9, plan.updatedAt().toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert plan: " + plan.id(), e );
        }
    }

    @Override
    public boolean update( final OverviewPlan plan )
    {
        Objects.requireNonNull( plan, "plan must not be null" );
        final String sql = "UPDATE overview_plan SET title = ?, summary_markdown = ?, status = ?, priority_levels = ?, "
                + "updated_at = ? WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, plan.title() );
            stmt.setString( 2, plan.summaryMarkdown() );
            stmt.setString( 3, plan.status().name() );
            stmt.setInt( 4, plan.priorityLevels() );
            stmt.setString( 5, plan.updatedAt().toString() );
            stmt.setString( 6, plan.id() );
            return stmt.executeUpdate() > 0;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to update plan: " + plan.id(), e );
        }
    }

    private static OverviewPlan mapRow( final ResultSet rs ) throws SQLException
    {
        return new OverviewPlan(
                rs.getString( "id" ),
                rs.getString( "project_id" ),
                rs.getString( "title" ),
                rs.getString( "summary_markdown" ),
                PlanStatus.valueOf( rs.getString( "status" ) ),
                rs.getInt( "priority_levels" ),
                rs.getInt( "is_default" ) == 1,
                Instant.parse( rs.getString( "created_at" ) ),
                Instant.parse( rs.getString( "updated_at" ) ) );
    }
}
