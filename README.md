# AI agent progress dashboard

You can use this local-first dashboard and MCP control plane to organize AI-driven work across **Projects**, **Blueprints**, and **Prioritized tasks**, while enforcing strict priority-tier gating and mandatory reviewer approval before lower-priority work proceeds.

## Key capabilities

- **Project and blueprint hierarchy**: Group work under top-level **Projects**. Creating a project automatically provisions a default **Blueprint**, and you can add additional blueprints under the same project when needed.
- **Configurable priority levels**: Choose between `1` and `10` priority tiers per blueprint (`P0` highest through `P(N-1)` lowest). New blueprints default to `3` tiers (`P0`, `P1`, `P2`).
- **Strict priority gating with reviewer approval**: Lower priority tiers stay locked until every higher-priority task in the same blueprint is implemented by a configured **Coder** model and approved by a configured **Reviewer** model (reaching `DONE` or `CANCELLED`).
- **Automatic preemption and unblocking**: Inserting or reopening a higher-priority task automatically moves running lower-priority `IN_PROGRESS` tasks to `BLOCKED` (`PREEMPTED_BY_HIGHER_PRIORITY`). Once the higher priority tier finishes, preempted tasks automatically return to `TODO` while manually blocked tasks stay `BLOCKED`.
- **Model roster control plane**: Select `1` **Orchestrator** model, `1+` **Coder** models, and `1+` **Reviewer** models per project, with optional per-blueprint overrides. MCP tools enforce role and model authorization on every call.
- **MCP-only agent interface**: AI agents and external harnesses interact exclusively over the local Quarkus MCP Streamable HTTP endpoint (`http://127.0.0.1:8080/mcp`).
- **Blueprint lifecycle controls**: New blueprints default to `DRAFT` so the Orchestrator can populate tasks while Coders wait for your **Approve & start blueprint** click. Pause or resume claiming at any time, archive finished blueprints, and use **Copy Orchestrator brief** for one-click agent handoff.
- **Human-in-the-loop intervention**: Edit or reprioritize tasks directly in the detail drawer (preserving preemption and tier-unlock invariants), post human guidance comments for agents, answer and unblock manual blockers inline, release crashed agent claims, or approve/request changes directly as a human reviewer.
- **Observability and model telemetry**: Surface a **Needs human attention** bar for draft approvals, tasks **Waiting on you** (`AWAITING_USER_INPUT`), manual blockers, stale claims (configurable via `dashboard.stale-claim-minutes`), and review loops (`>= 2` rejections), display automatic active coding/review durations and structured submission evidence, show live **Action needed in Antigravity** alerts (and a `(!)` tab badge) for pending file-edit or command approvals via passive hooks, and inspect per-model first-pass approval and speed metrics.
- **Local Web Components UI**: Runs directly from Quarkus static resources in dark mode by default (with a theme toggle) and streams real-time updates over Server-Sent Events (`/ui/api/events`).

## Prerequisites

- **Java 25** (`java -version`)
- **Modern web browser** supporting native ES modules, Web Components, and Server-Sent Events
- **MCP-compatible agent harness** (optional for browsing the UI, required for agent execution; for example, the Antigravity CLI `agy` with Streamable HTTP MCP support)
- **Python 3** (optional; required only if you enable the passive Antigravity approval-tracking hook in `scripts/antigravity-hook-bridge.py`)
- No global Gradle or Node.js installation is required; use the included Gradle Wrapper (`./gradlew`).

## Run locally

### Development mode with live coding and sample data

To start the dashboard in Quarkus dev mode with a pre-seeded sample project, run:

```bash
./gradlew quarkusDev
```

To run dev mode against a separate SQLite test database (optionally disabling dev sample seeding), set `QUARKUS_DATASOURCE_JDBC_URL` to a full absolute path (do not use `~`, which JDBC does not expand) and `_DEV_DASHBOARD_DEV_SEED_ENABLED=false`:

```bash
QUARKUS_DATASOURCE_JDBC_URL="jdbc:sqlite:/tmp/test-dashboard.db?transaction_mode=IMMEDIATE&foreign_keys=on&busy_timeout=5000&journal_mode=WAL" \
_DEV_DASHBOARD_DEV_SEED_ENABLED=false \
./gradlew quarkusDev
```

Open `http://127.0.0.1:8080` in your browser. By default, the embedded SQLite database is created automatically at `./data/dashboard.db`. On clean shutdown, the dashboard automatically checkpoints and truncates the SQLite WAL journal so you can back up or move the single `.db` file cleanly (if copying while the server is still running, also copy the sibling `-wal` and `-shm` files).

### Standalone local JAR

To build and run the packaged JVM application without dev-mode seeding, run:

```bash
./gradlew clean build
java --enable-native-access=ALL-UNNAMED -jar build/quarkus-app/quarkus-run.jar
```

To point the dashboard at a separate SQLite file (for example, when testing), override `quarkus.datasource.jdbc.url`:

```bash
java --enable-native-access=ALL-UNNAMED \
  -Dquarkus.datasource.jdbc.url="jdbc:sqlite:/tmp/test-dashboard.db?transaction_mode=IMMEDIATE&foreign_keys=on&busy_timeout=5000&journal_mode=WAL" \
  -jar build/quarkus-app/quarkus-run.jar
```

Open `http://127.0.0.1:8080` in your browser.

## Connect an MCP agent harness (for example, Antigravity)

You can keep this dashboard running locally and launch Antigravity inside any other project directory on your machine.

### 1. Register the MCP server globally

To make the dashboard's MCP tools available in every Antigravity session regardless of working directory, add (or merge) the **Streamable HTTP** endpoint into `~/.gemini/config/mcp_config.json`:

```json
{
  "mcpServers": {
    "ai-dashboard": {
      "url": "http://127.0.0.1:8080/mcp"
    }
  }
}
```

### 2. Install the `ai-dashboard` skill globally

This repository includes a kickoff skill in [.agents/skills/ai-dashboard/SKILL.md](.agents/skills/ai-dashboard/SKILL.md) that teaches Antigravity agents to sync available models, read your team configuration, and follow the priority-gated blueprint workflow.

By default, workspace skills under `.agents/skills/` apply only inside this repository. To make the skill available from any project directory, symlink (or copy) it into `~/.gemini/config/skills/`:

```bash
mkdir -p ~/.gemini/config/skills
ln -s /path/to/ai-dashboard/.agents/skills/ai-dashboard ~/.gemini/config/skills/ai-dashboard
```

### 3. (Optional) Approve or deny Antigravity file edits and commands from the dashboard UI

When Antigravity is about to run a file edit (`replace_file_content`, `multi_replace_file_content`, `write_to_file`, `edit_file`, `write_file`) or command (`run_command`), you can approve, deny, or defer it directly from the browser dashboard (with a pulsing banner and a `(!)` browser tab indicator). Register the included hook script [scripts/antigravity-hook-bridge.py](scripts/antigravity-hook-bridge.py) in `~/.gemini/config/hooks.json`:

```json
{
  "ai-dashboard-approval-tracker": {
    "PreToolUse": [
      {
        "matcher": "run_command|edit_file|write_file|write_to_file|replace_file_content|multi_replace_file_content|ask_question",
        "hooks": [
          {
            "type": "command",
            "command": "python3 /path/to/ai-dashboard/scripts/antigravity-hook-bridge.py",
            "timeout": 130
          }
        ]
      }
    ],
    "PostToolUse": [
      {
        "matcher": "run_command|edit_file|write_file|write_to_file|replace_file_content|multi_replace_file_content|ask_question",
        "hooks": [
          {
            "type": "command",
            "command": "python3 /path/to/ai-dashboard/scripts/antigravity-hook-bridge.py",
            "timeout": 5
          }
        ]
      }
    ],
    "Stop": [
      {
        "type": "command",
        "command": "python3 /path/to/ai-dashboard/scripts/antigravity-hook-bridge.py",
        "timeout": 5
      }
    ]
  }
}
```

How interactive Web UI approvals work:

- **Automatic terminal fallback**: When no browser tab is connected over SSE—or when you click **Web approvals: OFF** in the dashboard header—the server returns `{"decision": "ask"}` immediately (`< 5ms`) so Antigravity prompts you in the terminal as usual.
- **Approve or deny from the browser**: When connected, the top banner lets you click **Allow once**, **Allow \<tool\> in \<workspace\>** (adds an ephemeral in-memory rule for this dashboard session, revocable anytime via **Clear allow rules**), **Deny** (with an optional reason), or **Terminal** (hands off to the CLI prompt).
- **Timeout & safety**: `PreToolUse` waits up to `120s` (configurable via `AI_DASHBOARD_WAIT_SECONDS`, with `"timeout": 130` in `hooks.json` so the hook always returns cleanly), then falls back to `{"decision": "ask"}` in the terminal. Browser decision endpoints validate a per-startup `X-Dashboard-Token` CSRF header plus same-origin `Origin`/`Sec-Fetch-Site` checks, and Antigravity's own sandbox and organization policies remain fail-closed.
- **Passive-only mode & custom URL**: Set `AI_DASHBOARD_INTERACTIVE=0` for banner-only tracking without waiting, or set `AI_DASHBOARD_URL` if running on a non-default port (defaults to `http://127.0.0.1:8080`). Start a new Antigravity session after editing `~/.gemini/config/hooks.json` so the hooks take effect.

### 4. Start a session from another project directory

1. Ensure the dashboard is running locally (`./gradlew quarkusDev` or `quarkus-run.jar`) and open `http://127.0.0.1:8080`.
2. Start Antigravity inside your target repository (using your chosen Orchestrator model, for example `agy --model gemini-pro-orchestrator-neon`) and **start with `/swarm`** so Antigravity natively runs model-pinned **Coder** and **Reviewer** workers in parallel across all priority tiers.
   - In `/swarm`, only the **coordinator** has access to the `ai-dashboard` MCP server—the `ai-dashboard` skill automatically instructs the coordinator to act as the **MCP bridge** (claiming tasks, relaying progress/evidence, and recording each Reviewer worker's independent verdict under that worker's pinned model ID), while Coder and Reviewer workers stay focused inside your project workspace.
   - If you also want swarm workers to run build/test commands directly without hitting interactive permission timeouts, launch Antigravity with `--mode auto` (otherwise the coordinator runs build/test verification in its own session).
3. Choose either kickoff style inside that `/swarm` session:
   - **Browser-first**: Create a project and draft blueprint in the browser UI, select your **Orchestrator**, **Coder**, and **Reviewer** models, click **Copy Orchestrator brief**, and paste the brief into Antigravity.
   - **Harness-first**: Ask Antigravity to use the `ai-dashboard` skill to sync available models (`agy models`), create a project and draft blueprint for your repository, and break the blueprint into prioritized tasks.
4. Inspect the proposed tasks in the browser UI, click **Approve & start blueprint**, and reply `go` in your Antigravity session. Because the dashboard acts as a passive MCP control plane, it unlocks task claiming when you approve a blueprint, while your `/swarm` coordinator starts dispatching Coders and Reviewers once you tell it to proceed.
5. Monitor live coding progress, active durations, review submissions, and priority-tier unlocks over Server-Sent Events as the swarm loops through every priority tier (`P0 → P1 → ... → P(N-1)`) to completion.

### Standard agent workflow

1. Discover available harness models (in Antigravity, run `agy models`) and call `sync_available_models` with `harnessName: "Antigravity"`, the parsed `models`, and `replaceCatalog: true` so the browser's **Orchestrator**, **Coder**, and **Reviewer** selectors show only the models your harness can actually run.
2. Call `get_team_config` with `blueprintId` (or `projectId`) to discover the user-selected **Orchestrator**, **Coder**, and **Reviewer** models.
3. As the **Orchestrator** model, call `create_task` to break the blueprint into prioritized tasks (`P0`..`P(N-1)`). New blueprints start in `DRAFT` until you click **Approve & start blueprint** in the UI.
4. As an authorized **Coder** model, call `claim_next_task` with `role: "CODER"`, read any human guidance via `get_task_events`, report updates with `report_task_progress`, and hand off completed work with `submit_for_review` (including structured evidence).
5. As an authorized **Reviewer** model, call `claim_next_task` with `role: "REVIEWER"`, then call `approve_task` to complete the task (unlocking lower priority tiers when the active tier finishes) or `request_changes` to return it to `TODO`.

### Available MCP tools

| Tool name | Purpose |
| --- | --- |
| `list_models` | List enabled models in the local model catalog. |
| `sync_available_models` | Upsert the models available in a connecting harness (such as `agy models` in Antigravity) into the local catalog, optionally hiding placeholder models (`replaceCatalog: true`), and push a live UI update. |
| `list_projects` | List all projects with default blueprint IDs, team configs, active priority tiers, and completion percentages. |
| `create_project` | Create a project, its project-level model team, and its default blueprint. |
| `get_team_config` | Return the effective Orchestrator, Coder, and Reviewer models for a blueprint or project. |
| `get_model_telemetry` | Return per-model Coder and Reviewer performance metrics (coded count, first-pass approval %, change requests, blocks). |
| `list_blueprints` | List all blueprints belonging to a project. |
| `create_blueprint` | Create an additional blueprint with configurable priority levels and optional team overrides. |
| `get_blueprint` | Return the full blueprint snapshot, effective team config, active priority tier, attention alerts, and grouped priority lanes. |
| `create_task` | Create a prioritized task as the Orchestrator (preempting lower-priority `IN_PROGRESS` tasks to `BLOCKED`). |
| `update_task` | Update a task's title, description, or priority tier as the Orchestrator (applying preemption or tier-unlock rules). |
| `claim_next_task` | Atomically claim the next eligible `TODO` (`CODER`) or unassigned `IN_REVIEW` (`REVIEWER`) task in the active tier. |
| `start_task` | Start a specific `TODO` task as a configured `CODER` model if the priority gate is open. |
| `report_task_progress` | Record incremental progress (`0`–`100`) and a status note on an `IN_PROGRESS` task. |
| `submit_for_review` | Move an `IN_PROGRESS` task to `IN_REVIEW` with optional structured evidence (`branchOrCommit`, `changedFiles`, `testCommand`, `testSummary`, `diffSummary`). |
| `approve_task` | Approve an `IN_REVIEW` task as a configured `REVIEWER` model, unlocking the next tier and returning preempted tasks to `TODO`. |
| `request_changes` | Return an `IN_REVIEW` task to `TODO` with feedback while keeping lower priority tiers locked. |
| `block_task` | Mark a task as `BLOCKED` (`MANUAL` or `AWAITING_USER_INPUT`) with an explanation. |
| `request_user_input` | Mark a task as `BLOCKED (AWAITING_USER_INPUT)` with a clear question so the dashboard highlights **Waiting on you** on the task card, attention bar, and project sidebar. |
| `cancel_task` | Cancel a non-terminal task as the Orchestrator, triggering tier-unlock checks. |
| `get_task_events` | Retrieve the chronological audit trail for a task. |

## Build and verify

All source files and documentation use `UTF-8`, and every Java compilation task runs with `-Werror` and `-Xlint:all`. To run the full clean build, Spock specifications, and Quarkus MCP integration tests, execute:

```bash
./gradlew clean build
```

For system diagrams, end-to-end `/swarm` sequence flows, and design details, see [architecture.md](docs/architecture.md), [implementation-plan.md](docs/implementation-plan.md), and [workflow-plan.md](docs/workflow-plan.md).
