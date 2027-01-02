# AI agent progress dashboard

You can use this local-first dashboard and MCP control plane to organize AI-driven work across **Projects**, **Blueprints**, and **Prioritized tasks**, while enforcing strict priority-tier gating and mandatory reviewer approval before lower-priority work proceeds.

## Key capabilities

- **Project and blueprint hierarchy**: Group work under top-level **Projects**. Creating a project automatically provisions a default **Blueprint**, and you can add additional blueprints under the same project when needed.
- **Configurable priority levels**: Choose between `1` and `10` priority tiers per blueprint (`P0` highest through `P(N-1)` lowest). New blueprints default to `3` tiers (`P0`, `P1`, `P2`).
- **Strict priority gating with reviewer approval**: Lower priority tiers stay locked until every higher-priority task in the same blueprint is implemented by a configured **Coder** model and approved by a configured **Reviewer** model (reaching `DONE` or `CANCELLED`).
- **Automatic preemption and unblocking**: Inserting or reopening a higher-priority task automatically moves running lower-priority `IN_PROGRESS` tasks to `BLOCKED` (`PREEMPTED_BY_HIGHER_PRIORITY`). Once the higher priority tier finishes, preempted tasks automatically return to `TODO` while manually blocked tasks stay `BLOCKED`.
- **Model roster control plane**: Select `1` **Orchestrator** model, `1+` **Coder** models, and `1+` **Reviewer** models per project, with optional per-blueprint overrides. Workflow checks compare reported model IDs with team assignments. Keep the dashboard accessible only to trusted clients.
- **MCP-only agent interface**: AI agents and external harnesses interact exclusively over the local Quarkus MCP Streamable HTTP endpoint (`http://127.0.0.1:8080/mcp`).
- **Blueprint lifecycle controls**: New blueprints default to `DRAFT` so the Orchestrator can populate tasks while Coders wait for your **Approve & start blueprint** click. Pause or resume claiming at any time, archive finished blueprints, and use **Copy Codex brief** or **Copy Antigravity brief** for one-click agent handoff.
- **Human-in-the-loop intervention**: Edit or reprioritize tasks directly in the detail drawer (preserving preemption and tier-unlock invariants), post human guidance comments for agents, answer and unblock manual blockers inline, release crashed agent claims, or approve/request changes directly as a human reviewer.
- **Observability and model telemetry**: Surface a **Needs human attention** bar for draft approvals, tasks **Waiting on you** (`AWAITING_USER_INPUT`), manual blockers, stale claims (configurable via `dashboard.stale-claim-minutes`), and review loops (`>= 2` rejections), display automatic active coding/review durations and structured submission evidence, show live **Action needed in Antigravity** alerts (and a `(!)` tab badge) for pending file-edit or command approvals via passive hooks, and inspect per-model first-pass approval and speed metrics.
- **Local Web Components UI**: Runs directly from Quarkus static resources in dark mode by default (with a theme toggle) and streams real-time updates over Server-Sent Events (`/ui/api/events`).

Use **Messages** to inspect handoffs and exchange requests with agents. See [Cross-harness messaging](docs/messaging.md) for setup, mailbox permissions, and recovery instructions.

## Prerequisites

- **Java 25** (`java -version`)
- **Modern web browser** supporting native ES modules, Web Components, and Server-Sent Events
- **MCP-compatible agent harness** (optional for browsing the UI, required for agent execution; for example, the Antigravity CLI `agy` with Streamable HTTP MCP support)
- **Python 3** (optional; required only if you enable the passive Antigravity approval-tracking hook in `scripts/antigravity-hook-bridge.py`)
- No global Gradle or Node.js installation is required; use the included Gradle Wrapper (`./gradlew`).

## Run locally

### Configure local access before startup

Keep the dashboard that tracks this repository on a packaged build outside the checkout.
Quarkus dev mode can reload unfinished code and apply migrations between requests.
Use a disposable database for dev mode.

- For single-user access, leave `DASHBOARD_OPERATOR_SECRET` unset. Any process that can reach the loopback interface can use the operator API, including agents that share your host network. To restrict access, enable [optional browser sign-in](docs/operator-access.md#open-the-dashboard).
- For single-user MCP access, leave `DASHBOARD_MCP_CREDENTIALS` unset. To verify client identities, configure [MCP credentials and delegation](docs/coordinator-access.md).
- For Antigravity hooks, configure the separate [hook credential](docs/operator-access.md#connect-the-antigravity-hook).
- Keep credentials outside the checkout and agent workspaces. Never use the test fixtures as credentials.

Before upgrading, stop the dashboard and back up your database. Keep automatic Flyway repair disabled for normal startup. If validation fails, compare the migration history with the migrations on the branch that last opened the database. Repair can change migration history. It doesn't undo schema changes.

After upgrading from V5, [release and reacquire older assignments](docs/claims.md) before reporting progress.

### Choose a database location

**Always keep your live SQLite database outside every Git repository and every directory you mount into an agent workspace.** Keep the companion `-wal` and `-shm` files in the same directory. A `.gitignore` entry doesn't prevent an agent from reading or changing files in its workspace.

Without an override, the dashboard uses `./data/dashboard.db` relative to its working directory. If you start it from the repository root, that puts the database inside the checkout.

The examples use `$HOME/tmp/dashboard`. Choose another directory if you share that path with an agent. Use `$HOME` in the quoted JDBC URL so the shell expands it to an absolute path. JDBC doesn't expand `~`.

### Standalone local JAR

To run the packaged dashboard with your live database, use the following commands. If you already have a database, specify its existing path. A new path creates an empty database.

```bash
./gradlew clean build
mkdir -p "$HOME/tmp/dashboard"
QUARKUS_FLYWAY_REPAIR_AT_START=false \
QUARKUS_DATASOURCE_JDBC_URL="jdbc:sqlite:$HOME/tmp/dashboard/game-dashboard.db?transaction_mode=IMMEDIATE&foreign_keys=on&busy_timeout=5000&journal_mode=WAL" \
  java --enable-native-access=ALL-UNNAMED -jar build/quarkus-app/quarkus-run.jar
```

Check the database path in the startup log before opening `http://127.0.0.1:8080`. Before you move the database, stop the dashboard cleanly so it can checkpoint the SQLite write-ahead log.

### Development mode with live coding and sample data

Use a separate development database because Quarkus dev mode enables sample data by default.

```bash
mkdir -p "$HOME/tmp/dashboard"
QUARKUS_FLYWAY_REPAIR_AT_START=false \
QUARKUS_DATASOURCE_JDBC_URL="jdbc:sqlite:$HOME/tmp/dashboard/dev-dashboard.db?transaction_mode=IMMEDIATE&foreign_keys=on&busy_timeout=5000&journal_mode=WAL" \
  ./gradlew quarkusDev
```

To skip sample data, add `_DEV_DASHBOARD_DEV_SEED_ENABLED=false` before `./gradlew quarkusDev` in the same command. Keep database overrides scoped to the startup command so builds and tests don't inherit your live database URL.

## Connect an MCP agent harness (for example, Antigravity)

You can keep this dashboard running locally and launch Antigravity inside any other project directory on your machine.

### 1. Register the MCP server globally

For single-user access, connect both clients to `http://127.0.0.1:8080/mcp` without authorization headers.
Any process that can reach loopback can act as an agent. The dashboard checks the selected
team, task claims, and priority gates. It cannot verify who supplied an agent ID.
Keep the dashboard on loopback and avoid forwarding the port.

For Codex, add this entry to your user `config.toml` if you haven't configured the server yet.

```toml
[mcp_servers.ai-dashboard]
url = "http://127.0.0.1:8080/mcp"
```

To make the dashboard's MCP tools available in every Antigravity session regardless of working directory, add (or merge) the **Streamable HTTP** endpoint into `~/.gemini/config/mcp_config.json`:

```json
{
  "mcpServers": {
    "ai-dashboard": {
      "serverUrl": "http://127.0.0.1:8080/mcp"
    }
  }
}
```

Run `/mcp` in Antigravity CLI to reload the configuration and check the connection.

### 2. Install the `ai-dashboard` skill globally

This repository includes a kickoff skill in [.agents/skills/ai-dashboard/SKILL.md](.agents/skills/ai-dashboard/SKILL.md) that teaches Codex and Antigravity agents to sync available models, read your team configuration, and follow the priority-gated blueprint workflow.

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
- **Timeout & safety**: `PreToolUse` waits up to `120s` (configurable via `AI_DASHBOARD_WAIT_SECONDS`, with `"timeout": 130` in `hooks.json` so the hook always returns cleanly), then falls back to `{"decision": "ask"}` in the terminal. Browser decision endpoints validate a per-startup `X-Dashboard-Token` CSRF header, `X-Dashboard-Request: 1`, and same-origin `Origin`/`Sec-Fetch-Site` checks, and Antigravity's own sandbox and organization policies remain fail-closed.
- **Passive-only mode & custom URL**: Set `AI_DASHBOARD_INTERACTIVE=0` for banner-only tracking without waiting, or set `AI_DASHBOARD_URL` if running on a non-default port (defaults to `http://127.0.0.1:8080`). Start a new Antigravity session after editing `~/.gemini/config/hooks.json` so the hooks take effect.

### 4. Start a session from another project directory

1. Follow [Run locally](#run-locally) to start the dashboard with an external database, then open `http://127.0.0.1:8080`.
2. Start Antigravity inside your target repository (using your chosen Orchestrator model, for example `agy --model gemini-pro-orchestrator-neon`) and **start with `/swarm`** so Antigravity natively runs model-pinned **Coder** and **Reviewer** workers in parallel across all priority tiers.
   - In `/swarm`, only the **coordinator** has access to the `ai-dashboard` MCP server—the `ai-dashboard` skill automatically instructs the coordinator to act as the **MCP bridge** (claiming tasks, relaying progress/evidence, and recording each Reviewer worker's independent verdict under that worker's pinned model ID), while Coder and Reviewer workers stay focused inside your project workspace.
   - If you also want swarm workers to run build/test commands directly without hitting interactive permission timeouts, launch Antigravity with `--mode auto` (otherwise the coordinator runs build/test verification in its own session).
3. Choose either kickoff style inside that `/swarm` session:
   - **Browser-first**: Create a project and draft blueprint in the browser UI, select your **Orchestrator**, **Coder**, and **Reviewer** models, click **Copy Antigravity brief**, and paste the brief into Antigravity.
   - **Harness-first**: Ask Antigravity to use the `ai-dashboard` skill to sync available models (`agy models`), create a project and draft blueprint for your repository, and break the blueprint into prioritized tasks.
4. Inspect the proposed tasks in the browser UI, click **Approve & start blueprint**, and reply `go` in your Antigravity session. Because the dashboard acts as a passive MCP control plane, it unlocks task claiming when you approve a blueprint, while your `/swarm` coordinator starts dispatching Coders and Reviewers once you tell it to proceed.
5. Monitor live coding progress, active durations, review submissions, and priority-tier unlocks over Server-Sent Events as the swarm loops through every priority tier (`P0 → P1 → ... → P(N-1)`) to completion.

### Use Codex

Start Codex in your target repository with the shared skill available. In the
blueprint header, click **Copy Codex brief** and paste the result into Codex.
Keep native approval prompts enabled. Verify the selected model for each role
before assigning work. If the launcher hides a symlink target, install a copy
of the reviewed skill in its protected skills directory. Refresh copied skills
after an upgrade.

### Share a model catalog

V7 preserves existing model IDs, team assignments, and telemetry. It maps
legacy providers named `Antigravity` and `Codex` to their corresponding default
sources. Other legacy rows remain unscoped. If a team uses a legacy vendor
entry, you can select its newly discovered equivalent after checking the team.

With V7, each combination of harness, source, and native model ID has its own entry.
Use the dashboard `id` in team selections and MCP calls. Pass `nativeId` to
the harness. When two sources report the same native ID, the catalog allocates
a separate ID for the second entry. The provider label doesn't determine
ownership. Use a consistent, nonsecret, case-sensitive `sourceId` for each
additional account. If you omit it, the normalized harness name is the source.

### Standard agent workflow

1. Discover models in your harness. After a successful discovery, call `sync_available_models` with `harnessName`, the native `models`, and an optional `sourceId`. Skip failed or incomplete listings. Set `disableMissingFromHarness` only for complete snapshots of that source.
2. Call `get_team_config` with `blueprintId` (or `projectId`) to discover the user-selected **Orchestrator**, **Coder**, and **Reviewer** models.
3. As the **Orchestrator** model, call `create_task` to break the blueprint into prioritized tasks (`P0`..`P(N-1)`). New blueprints start in `DRAFT` until you click **Approve & start blueprint** in the UI.
4. As an authorized **Coder** model, call `claim_next_task` with `role: "CODER"`, read any human guidance via `get_task_events`, report updates with `report_task_progress`, and hand off completed work with `submit_for_review` (including structured evidence).
5. As an authorized **Reviewer** model, call `claim_next_task` with `role: "REVIEWER"`, then call `approve_task` to complete the task (unlocking lower priority tiers when the active tier finishes) or `request_changes` to return it to `TODO`.

### Available MCP tools

| Tool name | Purpose |
| --- | --- |
| `list_models` | List enabled models in the local model catalog. |
| `sync_available_models` | Update models for one harness and source. The legacy `replaceCatalog` flag now disables missing entries only within that source. |
| `list_projects` | List all projects with default blueprint IDs, team configs, active priority tiers, and completion percentages. |
| `create_project` | Create a project, its project-level model team, and its default blueprint. |
| `get_team_config` | Return the effective Orchestrator, Coder, and Reviewer models for a blueprint or project. |
| `get_model_telemetry` | Return per-model Coder and Reviewer performance metrics (coded count, first-pass approval %, change requests, blocks). |
| `list_blueprints` | List all blueprints belonging to a project. |
| `create_blueprint` | Create an additional blueprint with configurable priority levels and optional team overrides. |
| `update_blueprint` | Update a blueprint's title, Markdown summary, or priority tier count as the Orchestrator. |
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
| `send_message` | Send a directed message or broadcast with an idempotency key and optional work references. |
| `list_messages` | Read a page of inbox or sent messages without acknowledging them. |
| `reply_message` | Send a directed reply in an existing thread. |
| `acknowledge_message` | Confirm receipt for your mailbox without changing task state. |
| `agent_heartbeat` | Report activity or explicitly disconnect a session. |
| `list_active_agents` | Inspect recent, stale, and disconnected sessions. |

### MCP approval and claim requirements

When you use `create_project` or `create_blueprint`, omit `startImmediately` or set it to `false`.
The server rejects `true`. Use **Approve & start blueprint** in the dashboard to activate the draft.

For each worker assignment, use a distinct `agentId`. Save the returned `claimId` and send it with the same `agentId` and `modelId`
when you report progress, submit work, block a task, request input, or record a review.
After each submission, claim the review with a different worker ID from the coder.
If the operator releases your claim, discard pending results. When you coordinate a swarm,
relay the assigned worker's IDs. The server checks these values against the task.
It cannot authenticate the worker or verify independent execution from those values alone.

## Build and verify

All source files and documentation use `UTF-8`, and every Java compilation task runs with `-Werror` and `-Xlint:all`. To run the full clean build, Spock specifications, and Quarkus MCP integration tests, execute:

```bash
./gradlew clean build
```

For system diagrams, end-to-end `/swarm` sequence flows, and design details, see [architecture.md](docs/architecture.md), [implementation-plan.md](docs/implementation-plan.md), and [workflow-plan.md](docs/workflow-plan.md).
