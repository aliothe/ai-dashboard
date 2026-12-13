package se.acme.aidashboard.persistence;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.flywaydb.core.Flyway;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;

/**
 * Prepares the local SQLite database file, applies SQLite pragmas, and runs Flyway migrations on startup.
 *
 * <p>Thread safety: Invoked once during Quarkus startup before application traffic begins.</p>
 */
@ApplicationScoped
public class SqliteInitializer
{
    private static final Logger LOG = Logger.getLogger( SqliteInitializer.class );
    private static final String SQLITE_PREFIX = "jdbc:sqlite:";

    private final DataSource dataSource;
    private final Flyway flyway;
    private final String jdbcUrl;

    @Inject
    SqliteInitializer(
            final DataSource dataSource,
            final Flyway flyway,
            @ConfigProperty( name = "quarkus.datasource.jdbc.url" ) final String jdbcUrl )
    {
        this.dataSource = Objects.requireNonNull( dataSource, "dataSource must not be null" );
        this.flyway = Objects.requireNonNull( flyway, "flyway must not be null" );
        this.jdbcUrl = Objects.requireNonNull( jdbcUrl, "jdbcUrl must not be null" );
    }

    void onStart( @Observes @Priority( 10 ) final StartupEvent event )
    {
        ensureDatabaseDirectoryExists( jdbcUrl );
        configureSqlitePragmas();
        flyway.migrate();
        LOG.infof( "SQLite database initialized and Flyway migrations applied for %s", jdbcUrl );
    }

    void onStop( @Observes final ShutdownEvent event )
    {
        try( Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement() )
        {
            statement.execute( "PRAGMA wal_checkpoint(TRUNCATE)" );
            LOG.info( "Checkpointed and truncated SQLite WAL journal on shutdown" );
        }
        catch( final SQLException e )
        {
            LOG.warnf( e, "Failed to checkpoint SQLite WAL journal during shutdown" );
        }
    }

    private void configureSqlitePragmas()
    {
        try( Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement() )
        {
            statement.execute( "PRAGMA journal_mode = WAL" );
            statement.execute( "PRAGMA wal_autocheckpoint = 10" );
            statement.execute( "PRAGMA foreign_keys = ON" );
            statement.execute( "PRAGMA busy_timeout = 5000" );
        }
        catch( final SQLException e )
        {
            throw new IllegalStateException( "Failed to configure SQLite pragmas", e );
        }
    }

    static void ensureDatabaseDirectoryExists( final String url )
    {
        if( !url.startsWith( SQLITE_PREFIX ) )
        {
            return;
        }
        String remainder = url.substring( SQLITE_PREFIX.length() );
        final int queryIndex = remainder.indexOf( '?' );
        if( queryIndex >= 0 )
        {
            remainder = remainder.substring( 0, queryIndex );
        }
        if( remainder.isBlank() || ":memory:".equals( remainder ) || remainder.startsWith( "file::memory:" ) )
        {
            return;
        }
        if( remainder.startsWith( "file:" ) )
        {
            remainder = remainder.substring( "file:".length() );
        }
        final Path dbPath = Path.of( remainder ).toAbsolutePath().normalize();
        final Path parent = dbPath.getParent();
        if( parent != null )
        {
            try
            {
                Files.createDirectories( parent );
            }
            catch( final IOException e )
            {
                throw new UncheckedIOException( "Failed to create SQLite parent directory: " + parent, e );
            }
        }
    }
}
