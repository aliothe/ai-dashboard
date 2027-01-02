package se.acme.aidashboard.service;

import se.acme.aidashboard.domain.AgentRole;
import se.acme.aidashboard.domain.BlueprintId;
import se.acme.aidashboard.domain.Task;
import se.acme.aidashboard.domain.TaskEvidence;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Objects;

/**
 * Seeds a sample project, blueprint, and prioritized tasks when {@code dashboard.dev-seed.enabled=true} and the
 * local database has no projects yet.
 *
 * <p>Thread safety: Invoked once during Quarkus startup after Flyway migrations complete.</p>
 */
@ApplicationScoped
public class DevDataSeeder
{
    private static final Logger LOG = Logger.getLogger( DevDataSeeder.class );

    private final boolean enabled;
    private final ProjectService projectService;
    private final TaskWorkflowService workflowService;

    @Inject
    DevDataSeeder(
            @ConfigProperty( name = "dashboard.dev-seed.enabled", defaultValue = "false" ) final boolean enabled,
            final ProjectService projectService,
            final TaskWorkflowService workflowService )
    {
        this.enabled = enabled;
        this.projectService = Objects.requireNonNull( projectService, "projectService must not be null" );
        this.workflowService = Objects.requireNonNull( workflowService, "workflowService must not be null" );
    }

    void onStart( @Observes @Priority( 50 ) final StartupEvent event )
    {
        if( !enabled )
        {
            return;
        }
        if( !projectService.listProjectSummaries().isEmpty() )
        {
            return;
        }
        LOG.info( "Seeding sample project and priority-gated tasks for dev mode" );
        final ProjectService.CreatedProject created = projectService.createProject(
                "Sample AI Platform",
                "Demonstrates Orchestrator/Coder/Reviewer model routing and strict priority-tier gating.",
                "claude-opus-4",
                List.of( "claude-sonnet-4", "qwen2.5-coder-32b" ),
                List.of( "gemini-2.5-pro", "gpt-5" ),
                "Phase 1: Core Control Plane",
                "Establish database migrations, enforce strict priority gates, and wire MCP tools before building UI polish.",
                3,
                true );
        final BlueprintId blueprintId = created.defaultBlueprint().id();

        final Task p0a = workflowService.createTask(
                blueprintId,
                "orchestrator-main",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Verify SQLite WAL migrations and priority-gate invariants",
                "Run automated tests confirming lower tiers stay locked until P0 tasks are approved.",
                se.acme.aidashboard.domain.Priority.ofRank( 0 ) ).task();
        final Task p0b = workflowService.createTask(
                blueprintId,
                "orchestrator-main",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Expose MCP claim_next_task and review approval tools",
                "Verify role authorization rejects unauthorized models.",
                se.acme.aidashboard.domain.Priority.ofRank( 0 ) ).task();
        workflowService.createTask(
                blueprintId,
                "orchestrator-main",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Build Web Components priority lane lock indicators",
                "Locked until all P0 tasks are coded and approved by a configured Reviewer.",
                se.acme.aidashboard.domain.Priority.ofRank( 1 ) );
        workflowService.createTask(
                blueprintId,
                "orchestrator-main",
                AgentRole.ORCHESTRATOR,
                "claude-opus-4",
                "Add local MCP harness quickstart documentation",
                "Locked until P0 and P1 tiers finish.",
                se.acme.aidashboard.domain.Priority.ofRank( 2 ) );

        final var claimA = workflowService.startTask( p0a.id(), "coder-alpha", "claude-sonnet-4" );
        workflowService.reportProgress( p0a.id(), "coder-alpha", "claude-sonnet-4", claimA.claimId(), 100, "All Spock specs passing" );
        workflowService.submitForReview(
                p0a.id(),
                "coder-alpha",
                "claude-sonnet-4",
                claimA.claimId(),
                "Ready for Gemini 2.5 Pro review",
                new TaskEvidence(
                        "feat/priority-gate",
                        List.of(
                                "src/main/resources/db/migration/V1__initial_schema.sql",
                                "src/main/java/com/aidashboard/core/PriorityGatePolicy.java" ),
                        "./gradlew clean build",
                        "28 passed, 0 failed",
                        "Added SQLite WAL schema and functional-core priority gate invariants." ) );

        final var claimB = workflowService.startTask( p0b.id(), "coder-beta", "qwen2.5-coder-32b" );
        workflowService.reportProgress( p0b.id(), "coder-beta", "qwen2.5-coder-32b", claimB.claimId(), 65, "Implementing approve_task and request_changes tools" );
    }
}
