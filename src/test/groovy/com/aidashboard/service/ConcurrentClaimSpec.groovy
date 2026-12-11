package com.aidashboard.service

import com.aidashboard.domain.AgentRole
import com.aidashboard.domain.Priority
import com.aidashboard.domain.Task
import com.aidashboard.support.SqliteTestHarness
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
                3 )
        String planId = created.defaultPlan().id()

        List<String> p0Ids = ( 1..4 ).collect { idx ->
            harness.taskWorkflowService.createTask(
                    planId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
                    "P0 Task " + idx, "", Priority.ofRank( 0 ) ).task().id()
        }
        List<String> p1Ids = ( 1..4 ).collect { idx ->
            harness.taskWorkflowService.createTask(
                    planId, "orch", AgentRole.ORCHESTRATOR, "claude-opus-4",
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
                        planId, "coder-" + i, AgentRole.CODER, model )
            } as Callable<Optional<Task>> )
        }
        ready.await()
        start.countDown()

        List<String> claimedIds = futures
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
