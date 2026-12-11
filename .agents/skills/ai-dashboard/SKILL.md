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
2. **Discover the active project, blueprint, and model team**:
   - Call `list_projects` to locate the target project and its default `blueprintId` (or use the `blueprintId` provided by the user's **Copy Orchestrator brief** prompt).
   - Call `get_team_config` with `blueprintId` to retrieve the user-selected `orchestratorModelId`, `coderModelIds`, and `reviewerModelIds`.
   - Call `get_blueprint` with `blueprintId` to inspect `blueprint.status` (`DRAFT`, `ACTIVE`, `PAUSED`), configured `priorityLevels`, `activePriorityTier`, and existing tasks.

## Role execution rules

### Orchestrator role

- Break the blueprint into prioritized tasks (`P0` highest through `P(N-1)` lowest) using `create_task` with the configured `orchestratorModelId`.
- Refine descriptions or reprioritize tasks with `update_task`.
- If `blueprint.status` is `DRAFT`, summarize the proposed task breakdown for the user and explicitly tell them: *"Review the blueprint at `http://127.0.0.1:8080`, click **Approve & start blueprint**, and then reply `go` here so I can start executing tasks."* The dashboard is a passive MCP control plane and does not wake up an idle session automatically.
- Once the user confirms approval, call `get_blueprint` and `get_team_config` again to verify `blueprint.status == "ACTIVE"` and fetch the latest `coderModelIds` and `reviewerModelIds`.

### Dispatching model-pinned Coders and Reviewers in Antigravity

The dashboard verifies `modelId` against `coderModelIds` and `reviewerModelIds` on every MCP call. Always execute each role on an actual authorized model—never spoof another model's ID.

- **Pipeline coding and reviewing in parallel**: Do not wait for every task in a priority tier to finish coding before starting reviews. As soon as any task enters `IN_REVIEW` (or proactively when dispatching a tier), dispatch a Reviewer running on an authorized model from `reviewerModelIds` in parallel so reviews happen while Coders work on the remaining tasks in the tier.
- **Inside a `/swarm` session (recommended for multi-model teams)**:
  - Spawn Coder workers pinned to exact model IDs from `coderModelIds` (`swarm(action="add", name="coder", model="<coderModelId>", ...)`).
  - Spawn Reviewer workers pinned to exact model IDs from `reviewerModelIds` (`swarm(action="add", name="reviewer", model="<reviewerModelId>", ...)`).
  - Include `blueprintId`, the worker's exact `modelId`, and a reference to this `ai-dashboard` skill in each worker's brief.
- **Outside `/swarm` (single Antigravity CLI session)**:
  - Standard `invoke_subagent` only accepts generic tiers (`inherit`, `flash_lite`, `flash`, `pro`), not exact model IDs from `agy models`.
  - To run an exact model from `coderModelIds` or `reviewerModelIds`, invoke the CLI directly from the workspace (and run the Reviewer invocation in the background in parallel whenever a task enters `IN_REVIEW`):
    ```bash
    agy --model <authorized-model-id> -p "<concise Coder or Reviewer prompt including blueprintId and modelId>"
    ```
  - Alternatively, ask the user to start `/swarm` when coordinating parallel Coders and Reviewers across different model families.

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
