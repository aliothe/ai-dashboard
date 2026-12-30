---
name: ai-dashboard
description: >-
  Connects an Antigravity agent session to the local AI agent progress dashboard
  over MCP Streamable HTTP. Use this skill at the start of a session to sync
  available harness models, inspect the user-selected Orchestrator/Coder/Reviewer
  team, break blueprints into prioritized tasks, and report progress or
  reviews under strict priority gating.
---

# AI dashboard MCP workflow

Use this skill when collaborating with the local AI agent progress dashboard exposed at `http://127.0.0.1:8080/mcp`.

## Prerequisites

Before starting a session, ensure the local dashboard is running (`./gradlew quarkusDev` or the packaged JAR) and registered in `~/.gemini/config/mcp_config.json`:

```json
{
  "mcpServers": {
    "ai-dashboard": {
      "url": "http://127.0.0.1:8080/mcp"
    }
  }
}
```

## Session kickoff procedure

1. **Sync available models with the dashboard**:
   - In Antigravity, run `agy models` via your shell tool to fetch the live list of models available in your account (each output line contains `<model-id>  <display-name>`).
   - Call `sync_available_models` with:
     - `harnessName: "Antigravity"`
     - `models`: array of `{ "id": "<model-id>", "displayName": "<display-name>", "provider": "Antigravity" }` parsed from `agy models`
     - `replaceCatalog: true` (this disables unused placeholder models so the browser UI shows only models your Antigravity session can actually run)
   - Do this **before** calling `list_models` or `create_project` so the dashboard's **Model catalog** and team pickers update live via Server-Sent Events.
2. **Discover the active project, blueprints, and model team**:
   - Call `list_projects` to inspect each project, its `defaultBlueprintId`, and its embedded `blueprints` list (each showing `blueprint.id`, `title`, `status`, `activePriorityTier`, `completionPercent`, and `awaitingUserInputCount`).
   - When a project holds multiple blueprints (for example, an Engine blueprint and an Editor blueprint), call `list_blueprints` with `projectId` or use the exact `blueprintId` provided by the user's **Copy Orchestrator brief** prompt so every task and claim targets the intended blueprint.
   - To add another workstream under an existing project instead of creating a separate project, call `create_blueprint` with `projectId`, `title`, `summaryMarkdown`, optional `priorityLevels`, and optional per-blueprint team overrides.
   - Call `get_team_config` with `blueprintId` to retrieve the effective `orchestratorModelId`, `coderModelIds`, and `reviewerModelIds` (resolving any blueprint-level overrides on top of project defaults).
   - Call `get_blueprint` with `blueprintId` to inspect `blueprint.status` (`DRAFT`, `ACTIVE`, `PAUSED`, `COMPLETED`, `ARCHIVED`), configured `priorityLevels`, `activePriorityTier`, and existing tasks.

## Role execution rules

### Orchestrator role

- Break the target blueprint into prioritized tasks (`P0` highest through `P(N-1)` lowest) using `create_task` with the configured `orchestratorModelId` and that blueprint's exact `blueprintId`.
- Refine blueprint scope with `update_blueprint` (title, `summaryMarkdown`, or `priorityLevels`) and refine or reprioritize tasks with `update_task`. Priority gates stay strictly isolated per blueprint, so parallel workstreams in sibling blueprints do not block each other.
- Inspect per-blueprint or whole-project model metrics with `get_model_telemetry` (pass `blueprintId` for single-blueprint telemetry or `projectId` for project-wide telemetry).
- If `blueprint.status` is `DRAFT`, summarize the proposed task breakdown for the user and explicitly tell them: *"Review the blueprint at `http://127.0.0.1:8080`, click **Approve & start blueprint**, and then reply `go` here so I can start executing tasks."* The dashboard is a passive MCP control plane and does not wake up an idle session automatically.
- Once the user confirms approval, call `get_blueprint` and `get_team_config` again to verify `blueprint.status == "ACTIVE"` and fetch the latest `coderModelIds` and `reviewerModelIds`.
- **Drive the full priority-gated loop to completion**: Do not stop after coding a single tier. Keep coordinating Coders and Reviewers across `P0 → P1 → ... → P(N-1)` (re-dispatching Coders on `CHANGES_REQUESTED` and advancing as each tier unlocks) until `get_blueprint` reports `activePriorityTier == null` (all tasks complete), the blueprint is `PAUSED`, or a human decision is needed.
- **Flag when waiting on user input**: Whenever you or a worker must pause to ask the user a question, architectural choice, or permission approval on a task, call `request_user_input(taskId, agentId, role, modelId, question)` before prompting the user. This immediately highlights the task and project with a **Waiting on you** indicator in the dashboard UI. Once the user answers (in the UI or in chat), check `get_task_events` and resume the task.

### Dispatching model-pinned Coders and Reviewers in Antigravity

The dashboard verifies `modelId` against `coderModelIds` and `reviewerModelIds` on every MCP call. Always execute each role on an actual authorized model—never fabricate or spoof another model's work or verdict.

- **Pipeline coding and reviewing in parallel**: Do not wait for every task in a priority tier to finish coding before starting reviews. As soon as any task enters `IN_REVIEW`, assign an authorized Reviewer model in parallel so reviews run while Coders work on remaining tasks in the tier.
- **Inside a `/swarm` session (recommended — Coordinator-as-MCP-bridge pattern)**:
  - **Important Antigravity constraint**: Spawned `/swarm` workers do **not** have access to custom MCP servers (`ai-dashboard`) and should **not** read files outside the workspace (such as `~/.gemini/config/skills/ai-dashboard/SKILL.md`).
  - **Coordinator owns all `ai-dashboard` MCP calls**:
    1. Spawn Coder workers pinned to exact model IDs from `coderModelIds` (`swarm(action="add", name="coder", model="<coderModelId>", ...)`).
    2. Spawn Reviewer workers pinned to exact model IDs from `reviewerModelIds` (`swarm(action="add", name="reviewer", model="<reviewerModelId>", ...)`).
    3. For each Coder assignment, the coordinator calls `claim_next_task(blueprintId, agentId="<coder-worker-name>", role="CODER", modelId="<coder-pinned-modelId>")` and `get_task_events`, then pastes the task specification, acceptance criteria, and any `HUMAN_GUIDANCE` or prior `CHANGES_REQUESTED` feedback directly into the Coder worker's board brief. Do **not** instruct the worker to call `ai-dashboard` MCP tools or read `SKILL.md`.
    4. As the Coder worker posts progress and finishes edits on the board, the coordinator runs any required build/test verification (unless workers have shell auto-approval via `--mode auto`), relays `report_task_progress`, and calls `submit_for_review` with structured evidence under that Coder worker's `agentId` and `modelId`.
    5. As soon as a task enters `IN_REVIEW`, the coordinator calls `claim_next_task(blueprintId, agentId="<reviewer-worker-name>", role="REVIEWER", modelId="<reviewer-pinned-modelId>")` and briefs the Reviewer worker on the board with the changed files, test output, and acceptance criteria.
    6. Only after the Reviewer worker completes its independent code review and posts its verdict on the board does the coordinator relay `approve_task` or `request_changes` under that Reviewer worker's `agentId` and `modelId`.
- **Outside `/swarm` (single Antigravity CLI session)**:
  - Standard `invoke_subagent` only accepts generic tiers (`inherit`, `flash_lite`, `flash`, `pro`), not exact model IDs from `agy models`.
  - To run an exact model from `coderModelIds` or `reviewerModelIds` without blocking on interactive prompts, invoke the CLI directly from the workspace (and run the Reviewer invocation in the background in parallel whenever a task enters `IN_REVIEW`):
    ```bash
    agy --model <authorized-model-id> --mode auto -p "<concise Coder or Reviewer prompt including blueprintId and modelId>"
    ```
  - For multi-tier projects with distinct Coder and Reviewer models, recommend that the user start with `/swarm` using the Coordinator-as-MCP-bridge pattern above.

### Coder role

- Verify your model ID is in `coderModelIds`.
- Call `claim_next_task` with `role: "CODER"` to atomically claim the oldest `TODO` task in the highest active priority tier.
- Call `get_task_events` on your claimed task to read any `HUMAN_GUIDANCE` comments or prior `CHANGES_REQUESTED` review feedback.
- Send periodic progress heartbeats via `report_task_progress` so the dashboard does not flag your claim as **Stale**.
- If `report_task_progress` or `submit_for_review` returns a priority-gate preemption error, stop work on the preempted task and call `claim_next_task` to pick up the higher-priority task.
- When implementation and tests pass, call `submit_for_review` with structured evidence (`branchOrCommit`, `changedFiles`, `testCommand`, `testSummary`, `diffSummary`).

### Reviewer role

- Verify your model ID is in `reviewerModelIds`.
- Call `claim_next_task` with `role: "REVIEWER"` to claim the oldest unassigned `IN_REVIEW` task in the active priority tier.
- Inspect the submitted evidence and changes, then call either:
  - `approve_task` to mark the task `DONE` (automatically unlocking lower priority tiers and returning preempted tasks to `TODO` once the active tier completes), or
  - `request_changes` with clear, actionable feedback to return the task to `TODO` while keeping lower tiers locked.
