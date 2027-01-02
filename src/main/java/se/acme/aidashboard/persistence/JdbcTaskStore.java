package se.acme.aidashboard.persistence;

import se.acme.aidashboard.domain.BlockedReason;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.Priority;
import se.acme.aidashboard.domain.ProjectId;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvent;
import se.acme.aidashboard.domain.TaskEvidence;
import se.acme.aidashboard.domain.TaskId;
import se.acme.aidashboard.domain.TaskStatus;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.util.UUID;

/**
 * SQLite JDBC implementation of {@link TaskStore}.
 *
 * <p>Thread safety: Stateless and thread-safe when backed by a thread-safe {@link DataSource}.</p>
 */
@Singleton
public final class JdbcTaskStore implements TaskStore
{
    private static final ObjectMapper EVIDENCE_MAPPER = new ObjectMapper()
            .configure( DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false );
    private static final String TASK_COLUMNS = "id, blueprint_id, title, description, priority_rank, priority_label, status, "
            + "blocked_reason, progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id, "
            + "latest_note, evidence_json, version, created_at, updated_at, completed_at, claim_id";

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
    public List<Task> findByBlueprintId( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final String sql = "SELECT " + TASK_COLUMNS + " FROM task WHERE blueprint_id = ? "
                + "ORDER BY priority_rank ASC, created_at ASC, id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprintId.toString() );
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
            throw new PersistenceException( "Failed to list tasks for blueprint: " + blueprintId, e );
        }
    }

    @Override
    public List<Task> findByProjectId( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT t.id, t.blueprint_id, t.title, t.description, t.priority_rank, t.priority_label, t.status, "
                + "t.blocked_reason, t.progress_percent, t.coder_agent, t.coder_model_id, t.reviewer_agent, "
                + "t.reviewer_model_id, t.latest_note, t.evidence_json, t.version, t.created_at, t.updated_at, t.completed_at, t.claim_id "
                + "FROM task t INNER JOIN blueprint b ON t.blueprint_id = b.id WHERE b.project_id = ? "
                + "ORDER BY t.priority_rank ASC, t.created_at ASC, t.id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId.toString() );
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
    public Optional<Task> findById( final TaskId taskId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        final String sql = "SELECT " + TASK_COLUMNS + " FROM task WHERE id = ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, taskId.toString() );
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
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, task.id().toString() );
            stmt.setString( 2, task.blueprintId().toString() );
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
            stmt.setString( 15, serializeEvidence( task.evidence() ) );
            stmt.setInt( 16, task.version() );
            stmt.setString( 17, task.createdAt().toString() );
            stmt.setString( 18, task.updatedAt().toString() );
            setNullableString( stmt, 19, task.completedAt() == null ? null : task.completedAt().toString() );
            setNullableString( stmt, 20, task.claimId() == null ? null : task.claimId().toString() );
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
                + "reviewer_agent = ?, reviewer_model_id = ?, latest_note = ?, evidence_json = ?, version = ?, updated_at = ?, "
                + "completed_at = ?, claim_id = ? WHERE id = ? AND version = ?";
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
            stmt.setString( 13, serializeEvidence( task.evidence() ) );
            stmt.setInt( 14, task.version() );
            stmt.setString( 15, task.updatedAt().toString() );
            setNullableString( stmt, 16, task.completedAt() == null ? null : task.completedAt().toString() );
            setNullableString( stmt, 17, task.claimId() == null ? null : task.claimId().toString() );
            stmt.setString( 18, task.id().toString() );
            stmt.setInt( 19, expectedVersion );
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
            stmt.setString( 1, event.id().toString() );
            stmt.setString( 2, event.taskId().toString() );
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
    public List<TaskEvent> findEventsByTaskId( final TaskId taskId )
    {
        Objects.requireNonNull( taskId, "taskId must not be null" );
        final String sql = "SELECT id, task_id, agent_id, agent_role, model_id, event_type, message, progress_percent, "
                + "metadata_json, created_at FROM task_event WHERE task_id = ? ORDER BY created_at ASC, id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, taskId.toString() );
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
    public List<TaskEvent> findEventsByBlueprintId( final BlueprintId blueprintId )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final String sql = "SELECT e.id, e.task_id, e.agent_id, e.agent_role, e.model_id, e.event_type, e.message, "
                + "e.progress_percent, e.metadata_json, e.created_at "
                + "FROM task_event e INNER JOIN task t ON e.task_id = t.id WHERE t.blueprint_id = ? "
                + "ORDER BY e.created_at ASC, e.id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprintId.toString() );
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
            throw new PersistenceException( "Failed to list events for blueprint: " + blueprintId, e );
        }
    }

    @Override
    public List<TaskEvent> findEventsByProjectId( final ProjectId projectId )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final String sql = "SELECT e.id, e.task_id, e.agent_id, e.agent_role, e.model_id, e.event_type, e.message, "
                + "e.progress_percent, e.metadata_json, e.created_at "
                + "FROM task_event e INNER JOIN task t ON e.task_id = t.id "
                + "INNER JOIN blueprint b ON t.blueprint_id = b.id WHERE b.project_id = ? "
                + "ORDER BY e.created_at ASC, e.id ASC";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId.toString() );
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
            throw new PersistenceException( "Failed to list events for project: " + projectId, e );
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

    @Override
    public List<TaskEvent> findRecentEventsByProjectId( final ProjectId projectId, final int limit )
    {
        Objects.requireNonNull( projectId, "projectId must not be null" );
        final int safeLimit = Math.max( 1, Math.min( limit, 200 ) );
        final String sql = "SELECT e.id, e.task_id, e.agent_id, e.agent_role, e.model_id, e.event_type, e.message, "
                + "e.progress_percent, e.metadata_json, e.created_at "
                + "FROM task_event e INNER JOIN task t ON e.task_id = t.id "
                + "INNER JOIN blueprint b ON t.blueprint_id = b.id WHERE b.project_id = ? "
                + "ORDER BY e.created_at DESC, e.id DESC LIMIT ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, projectId.toString() );
            stmt.setInt( 2, safeLimit );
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
            throw new PersistenceException( "Failed to list recent task events for project: " + projectId, e );
        }
    }

    @Override
    public List<TaskEvent> findRecentEventsByBlueprintId( final BlueprintId blueprintId, final int limit )
    {
        Objects.requireNonNull( blueprintId, "blueprintId must not be null" );
        final int safeLimit = Math.max( 1, Math.min( limit, 200 ) );
        final String sql = "SELECT e.id, e.task_id, e.agent_id, e.agent_role, e.model_id, e.event_type, e.message, "
                + "e.progress_percent, e.metadata_json, e.created_at "
                + "FROM task_event e INNER JOIN task t ON e.task_id = t.id WHERE t.blueprint_id = ? "
                + "ORDER BY e.created_at DESC, e.id DESC LIMIT ?";
        try( Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement( sql ) )
        {
            stmt.setString( 1, blueprintId.toString() );
            stmt.setInt( 2, safeLimit );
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
            throw new PersistenceException( "Failed to list recent task events for blueprint: " + blueprintId, e );
        }
    }

    private static Task mapTask( final ResultSet rs ) throws SQLException
    {
        final String completedAtRaw = rs.getString( "completed_at" );
        final String claimId = rs.getString( "claim_id" );
        return new Task(
                TaskId.parse( rs.getString( "id" ) ),
                BlueprintId.parse( rs.getString( "blueprint_id" ) ),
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
                deserializeEvidence( rs.getString( "evidence_json" ) ),
                rs.getInt( "version" ),
                Instant.parse( rs.getString( "created_at" ) ),
                Instant.parse( rs.getString( "updated_at" ) ),
                completedAtRaw == null ? null : Instant.parse( completedAtRaw ),
                claimId == null ? null : UUID.fromString( claimId ) );
    }

    private static String serializeEvidence( final TaskEvidence evidence )
    {
        if( evidence == null || evidence.isEmpty() )
        {
            return "{}";
        }
        try
        {
            return EVIDENCE_MAPPER.writeValueAsString( evidence );
        }
        catch( final JsonProcessingException e )
        {
            throw new PersistenceException( "Failed to serialize task evidence", e );
        }
    }

    private static TaskEvidence deserializeEvidence( final String rawJson )
    {
        if( rawJson == null || rawJson.isBlank() || "{}".equals( rawJson.trim() ) )
        {
            return TaskEvidence.empty();
        }
        try
        {
            final TaskEvidence parsed = EVIDENCE_MAPPER.readValue( rawJson, TaskEvidence.class );
            return parsed == null ? TaskEvidence.empty() : parsed;
        }
        catch( final JsonProcessingException e )
        {
            throw new PersistenceException( "Failed to deserialize task evidence JSON", e );
        }
    }

    private static TaskEvent mapEvent( final ResultSet rs ) throws SQLException
    {
        final int progressValue = rs.getInt( "progress_percent" );
        final Integer progress = rs.wasNull() ? null : progressValue;
        return new TaskEvent(
                UUID.fromString( rs.getString( "id" ) ),
                TaskId.parse( rs.getString( "task_id" ) ),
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
