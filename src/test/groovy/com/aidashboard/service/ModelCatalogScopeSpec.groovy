package com.aidashboard.service

import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.DomainValidationException
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.service.ModelCatalogService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.sql.Connection
import java.sql.PreparedStatement

class ModelCatalogScopeSpec extends Specification
{
    @TempDir
    Path tempDir

    def "native collision and stale models stay isolated when #first syncs before #second"()
    {
        given:
        final def harness = new SqliteTestHarness( tempDir )
        final def catalog = harness.modelCatalogService
        catalog.registerModel( "shared", "Legacy model", "Manual" )

        when:
        catalog.syncAvailableModels( first, null, [ model( "shared", first ), model( "stale", first ) ], false )
        catalog.syncAvailableModels( second, null, [ model( "shared", second ), model( "stale", second ) ], false )
        catalog.syncAvailableModels( first, "other-account", [ model( "shared", "Other account" ) ], false )
        final def idBySource = catalog.listModels( true ).findAll { it.nativeId() == "shared" }.collectEntries {
            [ ( [ it.harnessName(), it.sourceId() ] ): it.id() ]
        }
        final def result = catalog.syncAvailableModels( first.toUpperCase( Locale.ROOT ), null,
                [ model( "shared", "Updated" ) ], true )

        then:
        result.updatedCount() == 1
        result.disabledCount() == 1
        final def enabled = catalog.listModels( false )
        enabled.findAll { it.nativeId() == "shared" }*.id().toSet().size() == 4
        enabled.find { it.id() == "shared" }.displayName() == "Legacy model"
        enabled.find { it.id() == idBySource[[ first, first ]] }.displayName() == "Updated"
        enabled.find { it.id() == idBySource[[ second, second ]] }.displayName() == second
        enabled.find { it.id() == idBySource[[ first, "other-account" ]] }.displayName() == "Other account"
        enabled.findAll { it.nativeId() == "stale" }*.harnessName() == [ second ]

        where:
        first         | second
        "codex"       | "antigravity"
        "antigravity" | "codex"
    }

    def "invalid snapshots preserve row state and emit no event"()
    {
        given:
        final def harness = new SqliteTestHarness( tempDir )
        final def catalog = harness.modelCatalogService
        catalog.syncAvailableModels( "Codex", [ model( "existing", "Existing" ) ], false )
        final def before = catalog.listModels( true )
        harness.events.clear()

        when:
        catalog.syncAvailableModels( "Codex", null, snapshot, true )

        then:
        thrown( DomainValidationException )
        catalog.listModels( true ) == before
        harness.events.published.isEmpty()

        where:
        snapshot << [ [], [ model( "new", "New" ), null ],
                      [ model( "existing", "Overwrite" ), model( " existing ", "Duplicate" ) ] ]
    }

    def "upgrade preserves catalog IDs, assigned teams, and historical telemetry"()
    {
        given:
        final def previous = new SqliteTestHarness( tempDir, "6" )
        try( Connection connection = previous.dataSource.getConnection()
             PreparedStatement statement = connection.prepareStatement(
                     "INSERT INTO model_catalog (id, display_name, provider, enabled, created_at) VALUES (?, ?, ?, 1, ?)" ) )
        {
            statement.setString( 1, "shared" )
            statement.setString( 2, "Legacy Codex" )
            statement.setString( 3, "Codex" )
            statement.setString( 4, previous.clock.instant().toString() )
            statement.executeUpdate()
        }

        final BlueprintId blueprintId = PersistentClaimSpec.createLegacyBlueprint( previous, "shared" )
        final def workflow = previous.taskWorkflowService
        final def task = workflow.createTask( blueprintId, "orch", AgentRole.ORCHESTRATOR,
                "claude-opus-4", "Legacy task", "", Priority.ofRank( 0 ) ).task()
        final def claim = workflow.startTask( task.id(), "coder", "shared" )
        workflow.submitForReview( task.id(), "coder", "shared", claim.claimId(), "Ready" )
        final def beforeTeam = previous.teamConfigService.getEffectiveBlueprintTeam( blueprintId )
        final def beforeMetrics = previous.modelTelemetryService.getBlueprintTelemetry( blueprintId )

        when:
        final def current = new SqliteTestHarness( tempDir )
        final def catalog = current.modelCatalogService
        catalog.syncAvailableModels( "Antigravity", [ model( "shared", "Antigravity model" ) ], true )
        catalog.syncAvailableModels( "Codex", [ model( "shared", "Codex model" ) ], true )

        then:
        beforeTeam.coderModelIds() == [ "shared" ]
        !beforeMetrics.isEmpty()
        current.teamConfigService.getEffectiveBlueprintTeam( blueprintId ) == beforeTeam
        current.modelTelemetryService.getBlueprintTelemetry( blueprintId ) == beforeMetrics
        final def matches = catalog.listModels( false ).findAll { it.nativeId() == "shared" }
        matches.size() == 2
        matches.find { it.id() == "shared" }.harnessName() == "codex"
        matches.find { it.id() == "shared" }.displayName() == "Codex model"
        matches.find { it.harnessName() == "antigravity" }.id() != "shared"
    }

    private static ModelCatalogService.ModelSyncItem model( final String nativeId, final String name )
    {
        return new ModelCatalogService.ModelSyncItem( nativeId, name, "Shared vendor" )
    }
}
