package com.aidashboard.support

import se.acme.aidashboard.domain.DashboardEvent
import se.acme.aidashboard.persistence.JdbcBlueprintStore
import se.acme.aidashboard.persistence.JdbcModelCatalogStore
import se.acme.aidashboard.persistence.JdbcProjectStore
import se.acme.aidashboard.persistence.JdbcTaskStore
import se.acme.aidashboard.persistence.JdbcTeamAssignmentStore
import se.acme.aidashboard.persistence.TransactionBoundary
import se.acme.aidashboard.service.BlueprintService
import se.acme.aidashboard.service.DashboardEventPublisher
import se.acme.aidashboard.service.ModelCatalogService
import se.acme.aidashboard.service.ModelTelemetryService
import se.acme.aidashboard.service.ProjectService
import se.acme.aidashboard.service.TaskWorkflowService
import se.acme.aidashboard.service.TeamConfigService
import io.smallrye.mutiny.Multi
import org.flywaydb.core.Flyway
import org.sqlite.SQLiteConfig
import org.sqlite.SQLiteDataSource

import javax.sql.DataSource
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.sql.Statement
import java.time.Clock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Supplier
import java.util.logging.Logger

/**
 * Composable SQLite test harness for running Spock specifications against real Flyway-migrated SQLite files.
 */
final class SqliteTestHarness
{
    final ModelCatalogService modelCatalogService
    final TeamConfigService teamConfigService
    final ProjectService projectService
    final BlueprintService blueprintService
    final TaskWorkflowService taskWorkflowService
    final ModelTelemetryService modelTelemetryService
    final CapturingEventPublisher events
    final Clock clock
    final DataSource dataSource

    SqliteTestHarness( final Path tempDir )
    {
        this( tempDir, "latest" )
    }

    SqliteTestHarness( final Path tempDir, final String migrationTarget )
    {
        final String dbFile = tempDir.resolve( "test-dashboard.db" ).toAbsolutePath().toString()
        final SQLiteConfig sqliteConfig = new SQLiteConfig()
        sqliteConfig.enforceForeignKeys( true )
        sqliteConfig.setBusyTimeout( 5000 )
        sqliteConfig.setJournalMode( SQLiteConfig.JournalMode.WAL )
        sqliteConfig.setTransactionMode( SQLiteConfig.TransactionMode.IMMEDIATE )
        final SQLiteDataSource rawDataSource = new SQLiteDataSource( sqliteConfig )
        rawDataSource.setUrl( "jdbc:sqlite:" + dbFile )
        this.dataSource = rawDataSource

        try( Connection conn = rawDataSource.getConnection();
             Statement stmt = conn.createStatement() )
        {
            stmt.execute( "PRAGMA journal_mode = WAL" )
            stmt.execute( "PRAGMA foreign_keys = ON" )
            stmt.execute( "PRAGMA busy_timeout = 5000" )
        }

        Flyway.configure()
                .dataSource( rawDataSource )
                .locations( "classpath:db/migration" )
                .target( migrationTarget )
                .load()
                .migrate()

        final ThreadLocalTxDataSource txDataSource = new ThreadLocalTxDataSource( rawDataSource )
        final TransactionBoundary txBoundary = txDataSource
        this.events = new CapturingEventPublisher()
        this.clock = Clock.systemUTC()

        final JdbcModelCatalogStore modelStore = new JdbcModelCatalogStore( txDataSource )
        final JdbcTeamAssignmentStore teamStore = new JdbcTeamAssignmentStore( txDataSource )
        final JdbcProjectStore projectStore = new JdbcProjectStore( txDataSource )
        final JdbcBlueprintStore blueprintStore = new JdbcBlueprintStore( txDataSource )
        final JdbcTaskStore taskStore = new JdbcTaskStore( txDataSource )

        this.modelCatalogService = new ModelCatalogService( modelStore, txBoundary, events, clock )
        this.teamConfigService = new TeamConfigService( projectStore, blueprintStore, modelStore, teamStore, txBoundary, events, clock )
        this.projectService = new ProjectService( projectStore, blueprintStore, taskStore, modelStore, teamStore, txBoundary, events, clock, 3 )
        this.blueprintService = new BlueprintService( projectStore, blueprintStore, taskStore, modelStore, teamStore, teamConfigService, txBoundary, events, clock, 3 )
        this.taskWorkflowService = new TaskWorkflowService( blueprintStore, taskStore, teamConfigService, txBoundary, events, clock )
        this.modelTelemetryService = new ModelTelemetryService( projectStore, blueprintStore, taskStore )
    }

    static final class CapturingEventPublisher implements DashboardEventPublisher
    {
        final List<DashboardEvent> published = new CopyOnWriteArrayList<>()

        @Override
        void publish( final DashboardEvent event )
        {
            published.add( event )
        }

        @Override
        Multi<DashboardEvent> stream()
        {
            return Multi.createFrom().empty()
        }

        void clear()
        {
            published.clear()
        }
    }

    private static final class ThreadLocalTxDataSource implements DataSource, TransactionBoundary
    {
        private final DataSource delegate
        private final ThreadLocal<Connection> activeConnection = new ThreadLocal<>()

        ThreadLocalTxDataSource( final DataSource delegate )
        {
            this.delegate = delegate
        }

        @Override
        <T> T inTransaction( final Supplier<T> action )
        {
            if( activeConnection.get() != null )
            {
                return action.get()
            }
            final Connection raw = delegate.getConnection()
            try
            {
                raw.setAutoCommit( false )
                activeConnection.set( raw )
                final T result = action.get()
                raw.commit()
                return result
            }
            catch( final Throwable t )
            {
                try
                {
                    raw.rollback()
                }
                catch( final SQLException suppressed )
                {
                    t.addSuppressed( suppressed )
                }
                if( t instanceof RuntimeException )
                {
                    throw ( RuntimeException ) t
                }
                throw new RuntimeException( t )
            }
            finally
            {
                activeConnection.remove()
                try
                {
                    raw.close()
                }
                catch( final SQLException ignored )
                {
                    // Closed during test teardown.
                }
            }
        }

        @Override
        Connection getConnection() throws SQLException
        {
            final Connection current = activeConnection.get()
            if( current != null )
            {
                return nonClosingProxy( current )
            }
            return delegate.getConnection()
        }

        @Override
        Connection getConnection( final String username, final String password ) throws SQLException
        {
            return getConnection()
        }

        private static Connection nonClosingProxy( final Connection target )
        {
            return ( Connection ) Proxy.newProxyInstance(
                    Connection.classLoader,
                    [ Connection ] as Class[],
                    ( proxy, method, args ) ->
                    {
                        if( "close" == method.name )
                        {
                            return null
                        }
                        try
                        {
                            return method.invoke( target, args )
                        }
                        catch( final java.lang.reflect.InvocationTargetException e )
                        {
                            throw e.targetException
                        }
                    } )
        }

        @Override
        PrintWriter getLogWriter() throws SQLException
        {
            return delegate.getLogWriter()
        }

        @Override
        void setLogWriter( final PrintWriter out ) throws SQLException
        {
            delegate.setLogWriter( out )
        }

        @Override
        void setLoginTimeout( final int seconds ) throws SQLException
        {
            delegate.setLoginTimeout( seconds )
        }

        @Override
        int getLoginTimeout() throws SQLException
        {
            return delegate.getLoginTimeout()
        }

        @Override
        Logger getParentLogger()
        {
            return Logger.getLogger( ThreadLocalTxDataSource.name )
        }

        @Override
        <T> T unwrap( final Class<T> iface ) throws SQLException
        {
            return delegate.unwrap( iface )
        }

        @Override
        boolean isWrapperFor( final Class<?> iface ) throws SQLException
        {
            return delegate.isWrapperFor( iface )
        }
    }
}
