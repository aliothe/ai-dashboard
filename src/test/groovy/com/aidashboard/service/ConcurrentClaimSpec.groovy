package com.aidashboard.service

import se.acme.aidashboard.domain.AgentRole
import se.acme.aidashboard.domain.BlueprintId
import se.acme.aidashboard.domain.Priority
import se.acme.aidashboard.domain.Task
import se.acme.aidashboard.domain.TaskId
import com.aidashboard.support.SqliteTestHarness
import se.acme.aidashboard.service.ProjectService
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

class ConcurrentClaimSpec extends Specification
{
    @TempDir
    Path tempDir

    def "concurrent coder agents claim each P0 task at most once and never cross into P1"()
    {
        given:
        SqliteTestHarness harness = new SqliteTestHarness( tempDir )
        ProjectService.CreatedProject created = harness.projectService.createProject(
                "Concurrency",
                "",
                "claude-opus-4",
                [ "claude-sonnet-4", "qwen2.5-coder-32b" ],
                [ "gemini-2.5-pro" ],
                null,
                null,
                3,
                true )
        BlueprintId blueprintId = created.defaultBlueprint().id()

        List<TaskId> p0Ids = ( 1..4 ).collect { idx ->
            harness.taskWorkflowService.createTask(
                    blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                    "P0 Task " + idx, "", Priority.ofRank( 0 ) ).task().id()
        }
        List<TaskId> p1Ids = ( 1..4 ).collect { idx ->
            harness.taskWorkflowService.createTask(
                    blueprintId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                    "P1 Task " + idx, "", Priority.ofRank( 1 ) ).task().id()
        }

        int workerCount = 8
        CountDownLatch ready = new CountDownLatch( workerCount )
        CountDownLatch start = new CountDownLatch( 1 )
        ExecutorService pool = Executors.newFixedThreadPool( workerCount )

        when:
        List<Future<Optional<Task>>> futures = ( 0..<workerCount ).collect { i ->
            String model = ( i % 2 == 0 ) ? "claude-sonnet-4" : "qwen2.5-coder-32b"
            pool.submit( {
                ready.countDown()
                start.await()
                return harness.taskWorkflowService.claimNextTask(
                        blueprintId, "coder-" + i, AgentRole.CODER, model )
            } as Callable<Optional<Task>> )
        }
        ready.await()
        start.countDown()

        List<TaskId> claimedIds = futures
                .collect { it.get() }
                .findAll { it.isPresent() }
                .collect { it.get().id() }
        pool.shutdown()

        then:
        claimedIds.size() == p0Ids.size()
        claimedIds.toSet() == p0Ids.toSet()
        claimedIds.disjoint( p1Ids )
    }
}
