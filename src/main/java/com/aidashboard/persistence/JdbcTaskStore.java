package com.aidashboard.persistence;

import com.aidashboard.domain.BlockedReason;
import com.aidashboard.domain.Priority;
import com.aidashboard.domain.Task;
import com.aidashboard.domain.TaskEvent;
import com.aidashboard.domain.TaskStatus;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * SQLite JDBC implementation of {@link TaskStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcTaskStore implements TaskStore
{
    private static final String TASK_COLUMNS = "id, plan_id, title, description, priority_rank, priority_label, status, "
            + "blocked_reason, progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id, "
            + "latest_note, version, created_at, updated_at, completed_at";

    private final DataSource dataSource;

    /**
     * Creates a new store backed by {@code dataSource}.
     *
     * @param dataSource JDBC data source; must not be {@code null}
     */
    @Inject
    public JdbcTaskStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
    }

    @Override
    public List<Task> findByPlanId( final String planId )
    {
        Objects.requireNonNull( planId, "planId must not be null" );
        final String sql = "SELECT " + TASK_COLUMNS + " FROM task WHERE plan_id = ? "
                + "ORDER BY priority_rank ASC, created_at ASC, id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, planId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<Task> tasks = new ArrayList<>();
                while( rs.next() )
                {
                    tasks.add( mapTask( rs ) );
                }
                return List.copyOf( tasks );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list tasks for plan: " + planId, e );
        }
    }

    @Override
    public List<Task> findByProjectId( final String projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT t.id, t.plan_id, t.title, t.description, t.priority_rank, t.priority_label, t.status, "
                + "t.blocked_reason, t.progress_percent, t.coder_agent, t.coder_model_id, t.reviewer_agent, "
                + "t.reviewer_model_id, t.latest_note, t.version, t.created_at, t.updated_at, t.completed_at "
                + "FROM task t INNER JOIN overview_plan p ON t.plan_id = p.id WHERE p.project_id = ? "
                + "ORDER BY t.priority_rank ASC, t.created_at ASC, t.id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<Task> tasks = new ArrayList<>();
                while( rs.next() )
                {
                    tasks.add( mapTask( rs ) );
                }
                return List.copyOf( tasks );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list tasks for project: " + projectId, e );
        }
    }

    @Override
    public Optional<Task> findById( final String taskId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        final String sql = "SELECT " + TASK_COLUMNS + " FROM task WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, taskId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                if( rs.next() )
                {
                    return Optional.of( mapTask( rs ) );
                }
                return Optional.empty();
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to load task: " + taskId, e );
        }
    }

    @Override
    public void insert( final Task task )
    {
        Objects.requireNonNull( task, "task must not be null" );
        final String sql = "INSERT INTO task (" + TASK_COLUMNS + ") "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, task.id() );
            stmt.setString( 2, task.planId() );
            stmt.setString( 3, task.title() );
            stmt.setString( 4, task.description() );
            stmt.setInt( 5, task.priority().rank() );
            stmt.setString( 6, task.priority().label() );
            stmt.setString( 7, task.status().name() );
            stmt.setString( 8, task.blockedReason().name() );
            stmt.setInt( 9, task.progressPercent() );
            setNullableString( stmt, 10, task.coderAgent() );
            setNullableString( stmt, 11, task.coderModelId() );
            setNullableString( stmt, 12, task.reviewerAgent() );
            setNullableString( stmt, 13, task.reviewerModelId() );
            stmt.setString( 14, task.latestNote() );
            stmt.setInt( 15, task.version() );
            stmt.setString( 16, task.createdAt().toString() );
            stmt.setString( 17, task.updatedAt().toString() );
            setNullableString( stmt, 18, task.completedAt() == null ? null : task.completedAt().toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert task: " + task.id(), e );
        }
    }

    @Override
    public boolean update( final Task task, final int expectedVersion )
    {
        Objects.requireNonNull( task, "task must not be null" );
        final String sql = "UPDATE task SET title = ?, description = ?, priority_rank = ?, priority_label = ?, "
                + "status = ?, blocked_reason = ?, progress_percent = ?, coder_agent = ?, coder_model_id = ?, "
                + "reviewer_agent = ?, reviewer_model_id = ?, latest_note = ?, version = ?, updated_at = ?, "
                + "completed_at = ? WHERE id = ? AND version = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, task.title() );
            stmt.setString( 2, task.description() );
            stmt.setInt( 3, task.priority().rank() );
            stmt.setString( 4, task.priority().label() );
            stmt.setString( 5, task.status().name() );
            stmt.setString( 6, task.blockedReason().name() );
            stmt.setInt( 7, task.progressPercent() );
            setNullableString( stmt, 8, task.coderAgent() );
            setNullableString( stmt, 9, task.coderModelId() );
            setNullableString( stmt, 10, task.reviewerAgent() );
            setNullableString( stmt, 11, task.reviewerModelId() );
            stmt.setString( 12, task.latestNote() );
            stmt.setInt( 13, task.version() );
            stmt.setString( 14, task.updatedAt().toString() );
            setNullableString( stmt, 15, task.completedAt() == null ? null : task.completedAt().toString() );
            stmt.setString( 16, task.id() );
            stmt.setInt( 17, expectedVersion );
            return stmt.executeUpdate() > 0;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to update task: " + task.id(), e );
        }
    }

    @Override
    public void insertEvent( final TaskEvent event )
    {
        Objects.requireNonNull( event, "event must not be null" );
        final String sql = "INSERT INTO task_event (id, task_id, agent_id, agent_role, model_id, event_type, message, "
                + "progress_percent, metadata_json, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, event.id() );
            stmt.setString( 2, event.taskId() );
            stmt.setString( 3, event.agentId() );
            stmt.setString( 4, event.agentRole() );
            setNullableString( stmt, 5, event.modelId() );
            stmt.setString( 6, event.eventType() );
            stmt.setString( 7, event.message() );
            if( event.progressPercent() == null )
            {
                stmt.setNull( 8, Types.INTEGER );
            }
            else
            {
                stmt.setInt( 8, event.progressPercent() );
            }
            stmt.setString( 9, event.metadataJson() );
            stmt.setString( 10, event.createdAt().toString() );
            stmt.executeUpdate();
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to insert task event for task: " + event.taskId(), e );
        }
    }

    @Override
    public List<TaskEvent> findEventsByTaskId( final String taskId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        final String sql = "SELECT id, task_id, agent_id, agent_role, model_id, event_type, message, progress_percent, "
                + "metadata_json, created_at FROM task_event WHERE task_id = ? ORDER BY created_at ASC, id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, taskId );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<TaskEvent> events = new ArrayList<>();
                while( rs.next() )
                {
                    events.add( mapEvent( rs ) );
                }
                return List.copyOf( events );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list events for task: " + taskId, e );
        }
    }

    @Override
    public List<TaskEvent> findRecentEvents( final int limit )
    {
        final int safeLimit = Math.max( 1, Math.min( limit, 200 ) );
        final String sql = "SELECT id, task_id, agent_id, agent_role, model_id, event_type, message, progress_percent, "
                + "metadata_json, created_at FROM task_event ORDER BY created_at DESC, id DESC LIMIT ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setInt( 1, safeLimit );
            try( ResultSet rs = stmt.executeQuery() )
            {
                final List<TaskEvent> events = new ArrayList<>();
                while( rs.next() )
                {
                    events.add( mapEvent( rs ) );
                }
                return List.copyOf( events );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to list recent task events", e );
        }
    }

    private static Task mapTask( final ResultSet rs ) throws SQLException
    {
        final String completedAtRaw = rs.getString( "completed_at" );
        return new Task(
                rs.getString( "id" ),
                rs.getString( "plan_id" ),
                rs.getString( "title" ),
                rs.getString( "description" ),
                Priority.ofRank( rs.getInt( "priority_rank" ) ),
                TaskStatus.valueOf( rs.getString( "status" ) ),
                BlockedReason.valueOf( rs.getString( "blocked_reason" ) ),
                rs.getInt( "progress_percent" ),
                rs.getString( "coder_agent" ),
                rs.getString( "coder_model_id" ),
                rs.getString( "reviewer_agent" ),
                rs.getString( "reviewer_model_id" ),
                rs.getString( "latest_note" ),
                rs.getInt( "version" ),
                Instant.parse( rs.getString( "created_at" ) ),
                Instant.parse( rs.getString( "updated_at" ) ),
                completedAtRaw == null ? null : Instant.parse( completedAtRaw ) );
    }

    private static TaskEvent mapEvent( final ResultSet rs ) throws SQLException
    {
        final int progressValue = rs.getInt( "progress_percent" );
        final Integer progress = rs.wasNull() ? null : progressValue;
        return new TaskEvent(
                rs.getString( "id" ),
                rs.getString( "task_id" ),
                rs.getString( "agent_id" ),
                rs.getString( "agent_role" ),
                rs.getString( "model_id" ),
                rs.getString( "event_type" ),
                rs.getString( "message" ),
                progress,
                rs.getString( "metadata_json" ),
                Instant.parse( rs.getString( "created_at" ) ) );
    }

    private static void setNullableString(
            final PreparedStatement stmt,
            final int index,
            final String value ) throws SQLException
    {
        if( value == null )
        {
            stmt.setNull( index, Types.VARCHAR );
        }
        else
        {
            stmt.setString( index, value );
        }
    }
}
