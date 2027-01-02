# Human workflow implementation plan

## Overview

You can use this plan to add human-in-the-loop workflow controls, inline intervention UX, and agent observability on top of the core Quarkus + SQLite + MCP dashboard in three sequential increments. Every increment preserves the functional-core / imperative-shell boundary, UTF-8 encoding, `-Werror -Xlint:all` compilation, and Spock unit test coverage.

## Increment 1: Blueprint lifecycle controls

### Goal

Give you explicit control over when AI Coders and Reviewers are allowed to start claiming work, plus one-click agent handoff from the browser.

### Schema and domain changes

- Add Flyway migrations `V2__plan_lifecycle_and_observability.sql` and `V3__rename_overview_plan_to_blueprint.sql`:
  - Expand `blueprint.status` to allow `DRAFT`, `ACTIVE`, `PAUSED`, `COMPLETED`, and `ARCHIVED`.
  - Add `evidence_json TEXT NOT NULL DEFAULT '{}'` to `task` (used by Increment 3 so schema evolution stays clean).
- Update `BlueprintStatus` enum with `DRAFT` and `PAUSED` and an `allowsAgentExecution()` helper (`this == ACTIVE`).
- Add `BlueprintNotActiveException` in `com.aidashboard.domain` carrying `blueprintId` and current `BlueprintStatus`.
- Extend `PriorityGatePolicy` (functional core) with `assertBlueprintActiveForExecution(Blueprint blueprint)` so `claim_next_task`, `start_task`, `report_task_progress`, `submit_for_review`, `approve_task`, and `request_changes` require `blueprint.status() == ACTIVE`.
- Allow the **Orchestrator** (`create_task`) and humans to populate and edit tasks while a blueprint is in `DRAFT` or `PAUSED`.

### Service, MCP, and UI changes

- `BlueprintService`:
  - Support optional `startImmediately` on `createProject` and `createBlueprint` (defaulting to `DRAFT` so you review the blueprint before Coders begin, with an option to start immediately).
  - Add `approveBlueprint(blueprintId)`, `pauseBlueprint(blueprintId)`, `resumeBlueprint(blueprintId)`, and `archiveBlueprint(blueprintId)` publishing `blueprint.updated` SSE events after commit.
- MCP tools:
  - Expose `BlueprintStatus` in `get_blueprint` and `list_blueprints`.
  - Add `McpToolExecutor` mapping for `BlueprintNotActiveException` so Coders/Reviewers receive a clear wait message when a blueprint is `DRAFT` or `PAUSED`.
- Web Components UI:
  - Display blueprint lifecycle badge (**Draft · Awaiting approval**, **Active**, **Paused**, **Completed**, **Archived**) in `<blueprint-header>`.
  - Add **Approve & start blueprint** button when `DRAFT`, **Pause claiming** button when `ACTIVE`, **Resume blueprint** button when `PAUSED`, and **Archive** action.
  - Use **Copy Codex brief** or **Copy Antigravity brief** to copy a ready-to-paste Markdown prompt containing the local MCP endpoint (`http://127.0.0.1:8080/mcp`), `projectId`, `blueprintId`, priority levels, and effective team models.

## Increment 2: Human intervention UX

### Goal

Let you edit, reprioritize, comment on, unblock, release crashed claims, and review tasks directly from the browser without browser `window.prompt()` popups.

### Domain, functional core, and service changes

- `TaskWorkflowService`:
  - `addHumanComment(taskId, actorId, comment)`: Appends a `HUMAN_GUIDANCE` `TaskEvent` and updates `latestNote` so agents see your instructions on their next `get_task_events` or `claim_next_task` call.
  - `updateTask(taskId, actorId, agentRole, modelId, title, description, newPriority)`: Updates task title, description, or priority tier inside a single transaction. If a non-terminal task moves to a strictly higher priority tier, runs `PriorityGatePolicy.tasksToPreempt(...)`; if it leaves a higher priority tier and clears the gate, runs `PriorityGatePolicy.tasksToAutoUnblock(...)`.
  - `releaseClaim(taskId, actorId, reason)`: Releases a wedged or crashed claim without losing history (`IN_PROGRESS` returns to `TODO` clearing `coderAgent`/`coderModelId`; assigned `IN_REVIEW` clears `reviewerAgent`/`reviewerModelId` while staying `IN_REVIEW`).
  - `approveTaskAsHuman(taskId, actorId, reviewNote)` and `requestChangesAsHuman(taskId, actorId, feedbackNote)`: Lets you perform the final review decision directly from the dashboard while still honoring priority-tier unlocking and auto-unblocking.
- MCP tools:
  - Add `update_task` for the Orchestrator to refine task scope or reprioritize tasks safely.
- UI endpoints and Web Components:
  - Add `/ui/api/tasks/{taskId}` (`PATCH` edit/reprioritize), `/ui/api/tasks/{taskId}/comments` (`POST`), `/ui/api/tasks/{taskId}/release` (`POST`), `/ui/api/tasks/{taskId}/human-approve` (`POST`), and `/ui/api/tasks/{taskId}/human-request-changes` (`POST`).
  - Replace all `window.prompt()` calls in `<task-detail-drawer>` with structured inline forms: **Edit task / priority**, **Post guidance comment**, **Answer & unblock**, **Release claim**, **Approve / Request changes**, and **Cancel / Reopen**.

## Increment 3: Observability and model telemetry

### Goal

Surface actionable alerts only when human intervention is needed, attach structured work evidence to submissions, and provide per-model performance metrics.

### Domain, functional core, and service changes

- `TaskEvidence` immutable record (`branchOrCommit`, `changedFiles`, `testCommand`, `testSummary`, `diffSummary`) persisted in `task.evidence_json` and accepted as optional arguments on MCP `submit_for_review`.
- Pure functional core `ObservabilityPolicy` in `com.aidashboard.core`:
  - `evaluateBlueprintAttention(Blueprint blueprint, List<Task> tasks, List<TaskEvent> blueprintEvents, Instant now, Duration staleThreshold)` returning `BlueprintAttentionSummary` (`needsHumanCount`, `awaitingBlueprintApproval`, `manualBlockedTaskIds`, `staleTaskIds`, `reviewLoopTaskIds`, and per-task `TaskHealth` map with `reviewCycles`, `stale`, `reviewLoop`, `idleSeconds`).
  - `computeModelTelemetry(List<Task> projectTasks, List<TaskEvent> projectEvents)` returning per-model `ModelTelemetry` rows (`modelId`, `tasksCoded`, `tasksApprovedAsCoder`, `changeRequestsReceived`, `firstPassApprovalRate`, `tasksReviewed`, `approvalsIssued`, `changeRequestsIssued`, `manualBlocks`).
- Expose `attention` and `taskHealth` in `BlueprintSnapshot`, add `GET /ui/api/projects/{projectId}/telemetry`, and add MCP `get_model_telemetry`.
- Web Components UI:
  - Add a **Needs attention** alert bar above the lanes showing counts and clickable shortcuts to manually blocked tasks, stale claims (`>= 15m` default, configurable via `dashboard.stale-claim-minutes`), review loops (`>= 2` rejections), and draft blueprints awaiting approval.
  - Display structured evidence (branch/commit, changed files, test summary) and elapsed/idle badges on `<task-card>` and `<task-detail-drawer>`.
  - Add a collapsible **Model telemetry** panel in the workspace and an **Archived blueprints** visibility toggle in `<blueprint-header>`.

## Verification plan

After each increment, run `./gradlew clean build` (Java 25, UTF-8, `-Werror -Xlint:all`) and verify:

1. **Increment 1**: Spock specs for `DRAFT`/`PAUSED`/`ACTIVE` execution gating, approval/pause/resume transitions, and Quarkus MCP integration test confirming Coders/Reviewers are blocked until blueprint approval.
2. **Increment 2**: Spock specs for reprioritization preemption and auto-unblocking, human guidance comments, claim release, and human review override, plus Quarkus UI/MCP integration assertions.
3. **Increment 3**: Spock specs for `ObservabilityPolicy` (stale detection, review-loop detection, first-pass approval rate, model telemetry), structured `TaskEvidence` persistence via MCP `submit_for_review`, and full `./gradlew clean build` passing with zero warnings.
