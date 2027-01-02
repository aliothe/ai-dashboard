package com.aidashboard.service

import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.Blueprint
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.BlueprintStatus
import se.acme.aidashboard.domain.Project
import se.acme.aidashboard.domain.ProjectId
import se.acme.aidashboard.domain.ProjectStatus
import se.acme.aidashboard.domain.TeamAssignment
import se.acme.aidashboard.domain.TeamScopeType
import se.acme.aidashboard.domain.InvalidTaskTransitionException
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskId
import se.acme.aidashboard.domain.TaskStatus
import se.acme.aidashboard.persistence.JdbcBlueprintStore
import se.acme.aidashboard.persistence.JdbcProjectStore
import se.acme.aidashboard.persistence.JdbcTeamAssignmentStore
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.sql.Connection
import java.sql.PreparedStatement
import java.time.Instant

class PersistentClaimSpec extends Specification
{
    @TempDir
    Path tempDir

    def "an active claim survives reopening the database"()
    {
        given:
        SqliteTestHarness original = new SqliteTestHarness( tempDir )
        BlueprintId blueprintId = createBlueprint( original )
        Task task = original.taskWorkflowService.createTask(
                blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4", "Persisted claim", "", Priority.ofRank( 0 ) ).task()
        Task claimed = original.taskWorkflowService.startTask( task.id(), "coder", "claude-sonnet-4" )

        when:
        SqliteTestHarness restarted = new SqliteTestHarness( tempDir )
        Task progressed = restarted.taskWorkflowService.reportProgress(
                task.id(), "coder", "claude-sonnet-4", claimed.claimId(), 50, "Resumed work" )

        then:
        claimed.claimId() != null
        progressed.claimId() == claimed.claimId()
        progressed.progressPercent() == 50
    }

    def "operators can release and workers can reacquire legacy coder and reviewer assignments after upgrading from V5"()
    {
        given:
        SqliteTestHarness legacy = new SqliteTestHarness( tempDir, "5" )
        BlueprintId blueprintId = createLegacyBlueprint( legacy, "claude-sonnet-4" )
        TaskId codingId = insertLegacyTask( legacy, blueprintId, TaskStatus.IN_PROGRESS )
        TaskId reviewId = insertLegacyTask( legacy, blueprintId, TaskStatus.IN_REVIEW )
        def workflow = new SqliteTestHarness( tempDir ).taskWorkflowService

        when:
        workflow.reportProgress( codingId, "coder", "claude-sonnet-4", null, 50, "Legacy coder" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        workflow.approveTask( reviewId, "reviewer", "gemini-2.5-pro", null, "Legacy reviewer" )

        then:
        thrown( InvalidTaskTransitionException )

        when:
        Task releasedCoding = workflow.releaseClaim( codingId, "operator", "Upgrade worker" )
        Task releasedReview = workflow.releaseClaim( reviewId, "operator", "Upgrade worker" )
        Task coderClaim = workflow.claimNextTask(
                blueprintId, "coder", AgentRole.CODER, "claude-sonnet-4" ).orElseThrow()
        Task reviewerClaim = workflow.claimNextTask(
                blueprintId, "reviewer", AgentRole.REVIEWER, "gemini-2.5-pro" ).orElseThrow()

        then:
        releasedCoding.status() == TaskStatus.TODO
        releasedCoding.coderAgent() == null
        releasedCoding.progressPercent() == 40
        releasedCoding.evidence().branchOrCommit() == "legacy"
        releasedReview.status() == TaskStatus.IN_REVIEW
        releasedReview.reviewerAgent() == null
        releasedReview.evidence().branchOrCommit() == "legacy"
        coderClaim.id() == codingId
        coderClaim.claimId() != null
        reviewerClaim.evidence() == releasedReview.evidence()
        reviewerClaim.id() == reviewId
        reviewerClaim.claimId() != null
        workflow.reportProgress( codingId, "coder", "claude-sonnet-4", coderClaim.claimId(), 50, "Current coder" )
                .progressPercent() == 50
        workflow.approveTask( reviewId, "reviewer", "gemini-2.5-pro", reviewerClaim.claimId(), "Current reviewer" )
                .task().status() == TaskStatus.DONE
    }

    static BlueprintId createLegacyBlueprint( final SqliteTestHarness harness, final String coderModelId )
    {
        final ProjectId projectId = ProjectId.random()
        final BlueprintId blueprintId = BlueprintId.random()
        final Instant now = harness.clock.instant()
        new JdbcProjectStore( harness.dataSource ).insert(
                new Project( projectId, "Legacy project", "", ProjectStatus.ACTIVE, now, now ) )
        new JdbcBlueprintStore( harness.dataSource ).insert(
                new Blueprint( blueprintId, projectId, "Legacy blueprint", "", BlueprintStatus.ACTIVE, 3, true, now, now ) )
        new JdbcTeamAssignmentStore( harness.dataSource ).replaceForScope( TeamScopeType.PROJECT, projectId.value(), [
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projectId.value(),
                        AgentRole.ORCHESTRATOR, "claude-opus-4", now ),
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projectId.value(),
                        AgentRole.CODER, coderModelId, now ),
                new TeamAssignment( UUID.randomUUID(), TeamScopeType.PROJECT, projectId.value(),
                        AgentRole.REVIEWER, "gemini-2.5-pro", now ) ] )
        return blueprintId
    }

    private static BlueprintId createBlueprint( final SqliteTestHarness harness )
    {
        return harness.projectService.createProject(
                "Persistent claims", "", "claude-opus-4", [ "claude-sonnet-4" ], [ "gemini-2.5-pro" ],
                "Claim recovery", "", 3, true ).defaultBlueprint().id()
    }

    private static TaskId insertLegacyTask(
            final SqliteTestHarness harness, final BlueprintId blueprintId, final TaskStatus status )
    {
        final TaskId id = TaskId.random()
        final String now = harness.clock.instant().toString()
        final String sql = '''
                INSERT INTO task (
                    id, blueprint_id, title, priority_rank, priority_label, status, progress_percent,
                    coder_agent, coder_model_id, reviewer_agent, reviewer_model_id, evidence_json, created_at, updated_at
                ) VALUES (?, ?, ?, 0, 'P0', ?, 40, 'coder', 'claude-sonnet-4', ?, ?, '{"branchOrCommit":"legacy"}', ?, ?)
                '''
        try( Connection connection = harness.dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement( sql ) )
        {
            statement.setString( 1, id.toString() )
            statement.setString( 2, blueprintId.toString() )
            statement.setString( 3, "Legacy " + status.name() )
            statement.setString( 4, status.name() )
            statement.setString( 5, status == TaskStatus.IN_REVIEW ? "reviewer" : null )
            statement.setString( 6, status == TaskStatus.IN_REVIEW ? "gemini-2.5-pro" : null )
            statement.setString( 7, now )
            statement.setString( 8, now )
            statement.executeUpdate()
        }
        return id
    }
}
