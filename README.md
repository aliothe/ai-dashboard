# AI agent progress dashboard

You can use this local-first dashboard and MCP control plane to organize AI-driven work across **Projects**, **Overview plans**, and **Prioritized tasks**, while enforcing strict priority-tier gating and mandatory reviewer approval before lower-priority work proceeds.

## Key capabilities

- **Project and overview plan hierarchy**: Group work under top-level **Projects**. Creating a project automatically provisions a default **Overview plan**, and you can add additional plans under the same project when needed.
- **Configurable priority levels**: Choose between `1` and `10` priority tiers per overview plan (`P0` highest through `P(N-1)` lowest). New plans default to `3` tiers (`P0`, `P1`, `P2`).
- **Strict priority gating with reviewer approval**: Lower priority tiers stay locked until every higher-priority task in the same plan is implemented by a configured **Coder** model and approved by a configured **Reviewer** model (reaching `DONE` or `CANCELLED`).
- **Automatic preemption and unblocking**: Inserting or reopening a higher-priority task automatically moves running lower-priority `IN_PROGRESS` tasks to `BLOCKED` (`PREEMPTED_BY_HIGHER_PRIORITY`). Once the higher priority tier finishes, preempted tasks automatically return to `TODO` while manually blocked tasks stay `BLOCKED`.
- **Model roster control plane**: Select `1` **Orchestrator** model, `1+` **Coder** models, and `1+` **Reviewer** models per project, with optional per-plan overrides. MCP tools enforce role and model authorization on every call.
- **MCP-only agent interface**: AI agents and external harnesses interact exclusively over the local Quarkus MCP Streamable HTTP endpoint (`http://127.0.0.1:8080/mcp`).
- **Local Web Components UI**: Runs directly from Quarkus static resources in dark mode by default (with a theme toggle) and streams real-time updates over Server-Sent Events (`/ui/api/events`).

## Prerequisites

- Java 25 (`java -version`)
- No global Gradle or Node.js installation is required; use the included Gradle Wrapper (`./gradlew`).

## Run locally

### Development mode with live coding and sample data

To start the dashboard in Quarkus dev mode with a pre-seeded sample project, run:

```bash
./gradlew quarkusDev
```

Open `http://127.0.0.1:8080` in your browser. The embedded SQLite database is created automatically at `./data/dashboard.db`.

### Standalone local JAR

To build and run the packaged JVM application without dev-mode seeding, run:

```bash
./gradlew clean build
java --enable-native-access=ALL-UNNAMED -jar build/quarkus-app/quarkus-run.jar
```

Open `http://127.0.0.1:8080` in your browser.

## Connect an MCP agent harness

Point your MCP-compatible orchestrator or agent client at the local Streamable HTTP endpoint:

```json
{
  "mcpServers": {
    "ai-dashboard": {
      "url": "http://127.0.0.1:8080/mcp"
    }
  }
}
```

### Standard agent workflow

1. Call `get_team_config` with `planId` (or `projectId`) to discover the user-selected **Orchestrator**, **Coder**, and **Reviewer** models.
2. As the **Orchestrator** model, call `create_task` to break the overview plan into prioritized tasks (`P0`..`P(N-1)`).
3. As an authorized **Coder** model, call `claim_next_task` with `role: "CODER"`, report updates with `report_task_progress`, and hand off completed work with `submit_for_review`.
4. As an authorized **Reviewer** model, call `claim_next_task` with `role: "REVIEWER"`, then call `approve_task` to complete the task (unlocking lower priority tiers when the active tier finishes) or `request_changes` to return it to `TODO`.

### Available MCP tools

| Tool name | Purpose |
| --- | --- |
| `list_models` | List enabled models in the local model catalog. |
| `list_projects` | List all projects with default plan IDs, team configs, active priority tiers, and completion percentages. |
| `create_project` | Create a project, its project-level model team, and its default overview plan. |
| `get_team_config` | Return the effective Orchestrator, Coder, and Reviewer models for a plan or project. |
| `list_plans` | List all overview plans belonging to a project. |
| `create_plan` | Create an additional overview plan with configurable priority levels and optional team overrides. |
| `get_plan` | Return the full overview plan snapshot, effective team config, active priority tier, and grouped priority lanes. |
| `create_task` | Create a prioritized task as the Orchestrator (preempting lower-priority `IN_PROGRESS` tasks to `BLOCKED`). |
| `claim_next_task` | Atomically claim the next eligible `TODO` (`CODER`) or unassigned `IN_REVIEW` (`REVIEWER`) task in the active tier. |
| `start_task` | Start a specific `TODO` task as a configured `CODER` model if the priority gate is open. |
| `report_task_progress` | Record incremental progress (`0`–`100`) and a status note on an `IN_PROGRESS` task. |
| `submit_for_review` | Move an `IN_PROGRESS` task to `IN_REVIEW` for a configured `REVIEWER` model. |
| `approve_task` | Approve an `IN_REVIEW` task as a configured `REVIEWER` model, unlocking the next tier and returning preempted tasks to `TODO`. |
| `request_changes` | Return an `IN_REVIEW` task to `TODO` with feedback while keeping lower priority tiers locked. |
| `block_task` | Mark a task as manually `BLOCKED` with an explanation. |
| `cancel_task` | Cancel a non-terminal task as the Orchestrator, triggering tier-unlock checks. |
| `get_task_events` | Retrieve the chronological audit trail for a task. |

## Build and verify

All source files and documentation use `UTF-8`, and every Java compilation task runs with `-Werror` and `-Xlint:all`. To run the full clean build, Spock specifications, and Quarkus MCP integration tests, execute:

```bash
./gradlew clean build
```

For architectural and design details, see [implementation-plan.md](docs/implementation-plan.md).
