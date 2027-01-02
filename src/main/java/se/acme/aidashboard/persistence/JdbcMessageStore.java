package se.acme.aidashboard.persistence;

import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import se.acme.aidashboard.domain.Message;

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
 * Stores messages and acknowledgement receipts in SQLite.
 *
 * <p>Thread safety: Stateless with a thread-safe data source.</p>
 */
@Singleton
public final class JdbcMessageStore implements MessageStore
{
    private final DataSource dataSource;

    /**
     * Creates a message store.
     *
     * @param dataSource transaction-aware SQLite data source
     */
    @Inject
    public JdbcMessageStore( final DataSource dataSource )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource" );
    }

    @Override
    public Optional<Message> findById( final String id, final Message.Actor viewer )
    {
        return select( viewer, "SELECT * FROM inbox_message WHERE id = ?", List.of( id ) ).stream().findFirst();
    }

    @Override
    public Optional<Message> findByRequest( final Message.Actor sender, final String requestId )
    {
        return select( sender, """
                SELECT * FROM inbox_message
                WHERE sender_provenance = ? AND sender_address = ? AND request_id = ?
                """, List.of( sender.provenance(), sender.address(), requestId ) ).stream().findFirst();
    }

    @Override
    public Message insert( final Message message, final String requestId )
    {
        final String sql = """
                INSERT INTO inbox_message (
                    id, thread_id, parent_id, sender_address, sender_session, sender_provenance,
                    recipient, recipient_provenance, subject, body, project_id, blueprint_id, task_id,
                    request_id, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING sequence
                """;
        try( Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement( sql ) )
        {
            statement.setString( 1, message.id() );
            statement.setString( 2, message.threadId() );
            statement.setString( 3, message.parentId() );
            statement.setString( 4, message.sender().address() );
            statement.setString( 5, message.sender().sessionId() );
            statement.setString( 6, message.sender().provenance() );
            statement.setString( 7, message.recipient() );
            statement.setString( 8, message.recipientProvenance() );
            statement.setString( 9, message.subject() );
            statement.setString( 10, message.body() );
            statement.setString( 11, message.projectId() );
            statement.setString( 12, message.blueprintId() );
            statement.setString( 13, message.taskId() );
            statement.setString( 14, requestId );
            statement.setString( 15, message.createdAt().toString() );
            try( ResultSet rows = statement.executeQuery() )
            {
                if( !rows.next() )
                {
                    throw new IllegalStateException( "Message insert returned no sequence" );
                }
                return withDelivery( message, rows.getLong( "sequence" ), List.of() );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to write message", e );
        }
    }

    @Override
    public boolean acknowledge( final String messageId, final Message.Actor actor, final Instant now )
    {
        final String sql = """
                INSERT INTO inbox_acknowledgement (message_id, recipient_provenance, recipient_address, acknowledged_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (message_id, recipient_provenance, recipient_address) DO NOTHING
                """;
        try( Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement( sql ) )
        {
            statement.setString( 1, messageId );
            statement.setString( 2, actor.provenance() );
            statement.setString( 3, actor.address() );
            statement.setString( 4, now.toString() );
            return statement.executeUpdate() == 1;
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to record acknowledgement", e );
        }
    }

    @Override
    public List<Message> list( final Message.Actor actor, final String folder, final long afterSequence, final int limit )
    {
        final String filter;
        final List<?> arguments;
        switch( folder )
        {
            case "inbox" ->
            {
                filter = """
                        (recipient = ? OR (recipient = '*' AND NOT (sender_address = ? AND sender_provenance = ?)))
                            AND (recipient_provenance = ? OR recipient_provenance IS NULL)
                        """;
                arguments = List.of( actor.address(), actor.address(), actor.provenance(), actor.provenance(),
                        afterSequence, limit );
            }
            case "sent" ->
            {
                filter = "sender_address = ? AND sender_provenance = ?";
                arguments = List.of( actor.address(), actor.provenance(), afterSequence, limit );
            }
            case "all" ->
            {
                filter = "? = 'OPERATOR'";
                arguments = List.of( actor.provenance(), afterSequence, limit );
            }
            default -> throw new IllegalArgumentException( "Unknown message folder" );
        }
        return select( actor, """
                SELECT * FROM inbox_message WHERE (%s) AND sequence > ? ORDER BY sequence LIMIT ?
                """.formatted( filter ), arguments );
    }

    private List<Message> select( final Message.Actor viewer, final String messageQuery, final List<?> arguments )
    {
        final String sql = """
                WITH selected AS (%s)
                SELECT selected.*, receipt.recipient_provenance AS ack_provenance, receipt.recipient_address AS ack_address
                FROM selected
                LEFT JOIN inbox_acknowledgement receipt ON receipt.message_id = selected.id
                    AND (receipt.recipient_provenance IN (?, 'OPERATOR') OR ? = 'OPERATOR')
                ORDER BY selected.sequence, receipt.recipient_provenance, receipt.recipient_address
                """.formatted( messageQuery );
        try( Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement( sql ) )
        {
            for( int index = 0; index < arguments.size(); index++ )
            {
                statement.setObject( index + 1, arguments.get( index ) );
            }
            statement.setString( arguments.size() + 1, viewer.provenance() );
            statement.setString( arguments.size() + 2, viewer.provenance() );
            try( ResultSet rows = statement.executeQuery() )
            {
                return collectMessages( rows, "OPERATOR".equals( viewer.provenance() ) );
            }
        }
        catch( final SQLException e )
        {
            throw new PersistenceException( "Failed to read messages", e );
        }
    }

    private static List<Message> collectMessages( final ResultSet rows, final boolean operator ) throws SQLException
    {
        final List<Message> messages = new ArrayList<>();
        final List<String> acknowledgements = new ArrayList<>();
        Message current = null;
        while( rows.next() )
        {
            if( current == null || rows.getLong( "sequence" ) != current.sequence() )
            {
                if( current != null )
                {
                    messages.add( withDelivery( current, current.sequence(), List.copyOf( acknowledgements ) ) );
                }
                acknowledgements.clear();
                current = mapRow( rows );
            }
            final String address = rows.getString( "ack_address" );
            if( address != null )
            {
                final String provenance = rows.getString( "ack_provenance" );
                acknowledgements.add( operator && !"OPERATOR".equals( provenance ) ? provenance + ":" + address : address );
            }
        }
        if( current != null )
        {
            messages.add( withDelivery( current, current.sequence(), List.copyOf( acknowledgements ) ) );
        }
        return List.copyOf( messages );
    }

    private static Message withDelivery( final Message message, final long sequence, final List<String> acknowledgedBy )
    {
        return new Message( sequence, message.id(), message.threadId(), message.parentId(), message.sender(),
                message.recipient(), message.recipientProvenance(), message.subject(), message.body(), message.projectId(),
                message.blueprintId(), message.taskId(), message.createdAt(), acknowledgedBy );
    }

    private static Message mapRow( final ResultSet row ) throws SQLException
    {
        return new Message( row.getLong( "sequence" ), row.getString( "id" ), row.getString( "thread_id" ),
                row.getString( "parent_id" ), new Message.Actor( row.getString( "sender_address" ),
                row.getString( "sender_session" ), row.getString( "sender_provenance" ) ),
                row.getString( "recipient" ), row.getString( "recipient_provenance" ), row.getString( "subject" ),
                row.getString( "body" ), row.getString( "project_id" ), row.getString( "blueprint_id" ),
                row.getString( "task_id" ), Instant.parse( row.getString( "created_at" ) ), List.of() );
    }
}
