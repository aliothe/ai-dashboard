# AI agent progress dashboard implementation plan

## Overview

You can use this plan to build a local-first AI agent progress dashboard and control plane with Quarkus, Gradle, embedded SQLite, Model Context Protocol (MCP), and standard Web Components. You configure which models act as **Orchestrator**, **Coders**, and **Reviewers** in the browser UI, while your external agent harness connects exclusively through the Quarkus MCP server to read team assignments, claim role-matched work, report progress, and submit or approve reviews.

The dashboard enforces a strict top-down hierarchy, role-based review workflow, and priority gate:

1. **Projects** sit at the top level, group related workstreams, and define the default **Team configuration** (1 **Orchestrator** model, 1+ **Coder** models, and 1+ **Reviewer** models).
2. **Blueprints** belong to a project and capture the goal, architectural summary, priority level count, and optional team overrides. Creating a project automatically creates a default blueprint so simple projects feel 1:1 while still allowing additional blueprints under the same project.
3. **Tasks** belong to a blueprint and are grouped by priority tier (`P0` through `P(N-1)`). Each blueprint defines its own number of priority levels (defaulting to `3`: `P0`, `P1`, and `P2`, configurable between `1` and `10`). The backend enforces strict tier gating so no lower-priority task can start, claim review, or complete until every higher-priority task in the same blueprint is coded, reviewed, and reaches a terminal state (`DONE` or `CANCELLED`).

## System architecture

The application compiles and runs as a single local Quarkus process with zero external infrastructure dependencies. Quarkus acts as the **control plane**—storing model selections, enforcing role/model authorization and priority gates, exposing MCP tools for your external agent harness, and serving the Web Components UI with live SSE updates. Both the MCP tools and the minimal UI endpoints delegate to the same domain services.

```mermaid
flowchart LR
    Harness["External agent harness (Orchestrator / Coders / Reviewers)"] -->|"MCP Streamable HTTP / SSE"| Mcp["Quarkus MCP tools (@Tool)"]
    Browser["Local browser (Web Components)"] -->|"GET / static assets"| Static["Quarkus static resources"]
    Browser -->|"Minimal UI JSON API"| UiApi["Quarkus UI endpoints (/ui/api)"]
    Browser <-->|"GET /ui/api/events (SSE)"| Events["SSE event broadcaster"]
    Mcp --> Service["Domain services, team router, and priority gate"]
    UiApi --> Service
    Service --> Events
    Service --> Repo["JDBC repositories (Agroal)"]
    Repo --> DB[("Embedded SQLite (WAL mode)")]
```

## Technology stack

| Component | Selection | Rationale |
| --- | --- | --- |
| Build tool | Latest Gradle (Kotlin DSL, `build.gradle.kts`) via Gradle Wrapper (`./gradlew`) | Provides reproducible local builds on Java 25 and native Quarkus plugin support (`io.quarkus`). |
| Backend framework | Quarkus latest LTS (`3.40.x`) on Java 25 | Delivers fast startup, live coding via `./gradlew quarkusDev`, native MCP support, and built-in HTTP/SSE serving. |
| Unit testing | Spock Framework (`spock-core`) + Quarkus JUnit 5 (`@QuarkusTest`) | Uses expressive Spock specifications for unit and workflow tests wherever possible, with JUnit 5 for Quarkus container/MCP integration tests. |
| Agent interface | `io.quarkiverse.mcp:quarkus-mcp-server-http` | Exposes typed `@Tool` methods over Streamable HTTP and legacy HTTP/SSE in the same Quarkus server—no agent-facing REST API needed. |
| Persistence | Embedded SQLite (`org.xerial:sqlite-jdbc`) + `quarkus-agroal` + Flyway | Stores all state in a single local file (`./data/dashboard.db`) with schema versioning and zero setup. |
| Data access | Explicit JDBC repositories with immutable Java `record` models | Avoids SQLite ORM dialect limitations, enables explicit `BEGIN IMMEDIATE` write transactions for strict gate enforcement, and follows Effective Java immutability standards. |
| Frontend UI | Native Web Components (Custom Elements, Shadow DOM, ES modules) | Runs directly in modern browsers from `src/main/resources/META-INF/resources` with no Node.js toolchain required. |
| Real-time UI updates | Server-Sent Events (`text/event-stream`) | Pushes task progress, review transitions, team config updates, preemption changes, and gate unlock events to connected browsers without polling. |

### Build and encoding standards

- **UTF-8 everywhere**: Every Java source file, SQL migration, static web asset, HTML/CSS/JS file, and Markdown document uses UTF-8 encoding. Configure `.editorconfig` (`charset = utf-8`), `<meta charset="UTF-8">` in `index.html`, and explicit UTF-8 encoding on Gradle `JavaCompile`, `Javadoc`, and `Test` tasks (`options.encoding = "UTF-8"`).
- **Zero-warning Java compilation**: Configure every `JavaCompile` task (both main and test sources) in `build.gradle.kts` with `-Werror` and `-Xlint:all` (`options.compilerArgs.addAll(listOf("-Werror", "-Xlint:all", "-parameters"))`) so any compiler warning fails the build immediately.

## Domain model and database schema

### Entity relationships

```mermaid
erDiagram
    MODEL_CATALOG ||--o{ TEAM_ASSIGNMENT : selected_in
    PROJECT ||--o{ BLUEPRINT : contains
    PROJECT ||--o{ TEAM_ASSIGNMENT : configures_default
    BLUEPRINT ||--o{ TEAM_ASSIGNMENT : optionally_overrides
    BLUEPRINT ||--o{ TASK : breaks_down_into
    TASK ||--o{ TASK_EVENT : records

    MODEL_CATALOG {
        text id PK
        text display_name
        text provider
        int enabled
        text created_at
    }

    TEAM_ASSIGNMENT {
        text id PK
        text scope_type
        text scope_id
        text role
        text model_id FK
        text created_at
    }

    PROJECT {
        text id PK
        text name
        text description
        text status
        text created_at
        text updated_at
    }

    BLUEPRINT {
        text id PK
        text project_id FK
        text title
        text summary_markdown
        text status
        int priority_levels
        int is_default
        text created_at
        text updated_at
    }

    TASK {
        text id PK
        text blueprint_id FK
        text title
        text description
        int priority_rank
        text priority_label
        text status
        text blocked_reason
        int progress_percent
        text coder_agent
        text coder_model_id
        text reviewer_agent
        text reviewer_model_id
        text latest_note
        int version
        text created_at
        text updated_at
        text completed_at
    }

    TASK_EVENT {
        text id PK
        text task_id FK
        text agent_id
        text agent_role
        text model_id
        text event_type
        text message
        int progress_percent
        text metadata_json
        text created_at
    }
```

### Model catalog and team configuration

To let you choose models cleanly without hardcoding vendor lists in Java:

- **`MODEL_CATALOG`**: Stores available model entries (`id`, `displayName`, `provider`, `enabled`). You can seed common local and cloud models via `application.properties` or migration defaults, and add or disable models directly from the **Models** settings panel in the browser UI.
- **`TEAM_ASSIGNMENT`**: Stores model-to-role assignments scoped to either `PROJECT` (default team for all blueprints in that project) or `BLUEPRINT` (optional override for a specific blueprint):
  - `ORCHESTRATOR`: Exactly `1` model per effective team configuration.
  - `CODER`: `1` or more models eligible to claim `TODO` tasks and submit work for review.
  - `REVIEWER`: `1` or more models eligible to claim `IN_REVIEW` tasks and approve or request changes.
- **Effective team resolution (`TeamConfig`)**: When a blueprint has one or more `BLUEPRINT`-scoped assignments for a role, those assignments override the project's assignments for that role; otherwise, the blueprint inherits the `PROJECT`-scoped assignments.

### Key domain types

To enforce immutability and type safety, define domain models as Java `record` types and closed `enum` types:

- `Priority`: Immutable value `record Priority(int rank)` with static factory methods (`Priority.ofRank(int rank)` and `Priority.parse(String label)` for `"P0"`, `"P1"`, etc.) and a `label()` method returning `"P" + rank`. Lower integer values represent higher priority (`0` = highest). Each `Blueprint` stores `priorityLevels` (default `3`, valid range `1` to `10`, default configurable via `dashboard.default-priority-levels=3`), and task creation validates `0 <= rank < blueprint.priorityLevels()`. Reducing `priorityLevels` on an existing blueprint is rejected if any task exists in a removed tier (`priority_rank >= newPriorityLevels`).
- `AgentRole`: Enum with values `ORCHESTRATOR`, `CODER`, and `REVIEWER`.
- `TaskStatus`: Enum with states `TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `DONE`, and `CANCELLED`.
- `BlockedReason`: Enum with values `NONE`, `PREEMPTED_BY_HIGHER_PRIORITY`, and `MANUAL`. Distinguishing preemption from manual blockers ensures automatic unblocking never clears a manually reported blocker.
- `ModelDefinition`, `TeamConfig`, `Project`, `Blueprint`, `Task`, and `TaskEvent`: Immutable `record` classes with compact constructors validating non-null fields, unmodifiable collections (`List.copyOf` / `Set.copyOf`), and `progressPercent` bounds (`0` to `100`).
- `BlueprintSnapshot`: Read-only snapshot exposing the blueprint metadata, effective `TeamConfig`, computed `activePriorityTier`, completion percentage, task groups by priority, and per-tier lock metadata.

### SQLite configuration

To prevent write contention and `SQLITE_BUSY` failures when multiple agents report progress concurrently, configure SQLite on startup with the following pragmas:

- `PRAGMA journal_mode = WAL;` to allow concurrent reads while a write transaction executes.
- `PRAGMA foreign_keys = ON;` to enforce referential integrity across models, projects, plans, tasks, and events.
- `PRAGMA busy_timeout = 5000;` to retry brief write lock waits cleanly.

## Priority gating and review workflow rules

Strict priority gating combined with mandatory reviewer approval is the core domain invariant. `TaskWorkflowService` enforces every role check, gate check, preemption, and auto-unblock transition inside a single SQLite `BEGIN IMMEDIATE` write transaction so concurrent agents cannot bypass rules through race conditions.

### Task state flow

```mermaid
stateDiagram-v2
    [*] --> TODO
    TODO --> IN_PROGRESS: Coder claims or starts (active tier only)
    IN_PROGRESS --> IN_REVIEW: Coder submits work for review
    IN_PROGRESS --> BLOCKED: Manual block OR preempted by higher-priority task
    BLOCKED --> TODO: Higher tier completes (auto-unblock if preempted) OR manual unblock
    IN_REVIEW --> DONE: Reviewer approves (active tier only)
    IN_REVIEW --> TODO: Reviewer requests changes
    TODO --> CANCELLED: Orchestrator or human cancels
    IN_PROGRESS --> CANCELLED: Orchestrator or human cancels
    BLOCKED --> CANCELLED: Orchestrator or human cancels
    IN_REVIEW --> CANCELLED: Orchestrator or human cancels
```

### Gate definition

- **Terminal states**: `DONE` and `CANCELLED`.
- **Non-terminal states**: `TODO`, `IN_PROGRESS`, `IN_REVIEW`, and `BLOCKED`.
- **Active priority tier**: For a given `blueprint_id`, the active tier is `MIN(priority_rank)` across all tasks in non-terminal states. Because `IN_REVIEW` is non-terminal, lower-priority tasks stay locked until every higher-priority task is both coded and approved by a configured reviewer.

### Enforcement and preemption rules

1. **Role and model verification**: Before any agent claims, starts, submits, reviews, or approves a task, the service resolves the blueprint's effective `TeamConfig` and verifies that `modelId` is configured for the requested `AgentRole` (`ORCHESTRATOR`, `CODER`, or `REVIEWER`). Unauthorized model/role combinations fail with `UnauthorizedModelRoleException` listing the allowed models for that role.
2. **Priority gate check**: Before a `CODER` transitions a task `T` from `TODO` to `IN_PROGRESS`, or before a `REVIEWER` claims or approves an `IN_REVIEW` task `T`, the service verifies no non-terminal task exists in `T.blueprintId()` with `priority_rank < T.priorityRank()`.
   - If higher-priority tasks remain non-terminal, the service throws `PriorityGateBlockedException` listing the blocking `taskId`, `title`, `priority`, and `status` values.
3. **Atomic role-aware claiming (`claim_next_task`)**: Inside `BEGIN IMMEDIATE`, `claim_next_task(blueprintId, agentId, role, modelId)` validates `(role, modelId)` against the effective `TeamConfig`, finds the active priority tier, and:
   - For `CODER`: Claims the oldest `TODO` task in the active tier, sets `coder_agent`, `coder_model_id`, and `status = IN_PROGRESS`, and logs a `CLAIMED_FOR_CODING` event.
   - For `REVIEWER`: Claims the oldest unassigned `IN_REVIEW` task in the active tier, sets `reviewer_agent` and `reviewer_model_id`, and logs a `CLAIMED_FOR_REVIEW` event.
   - If no matching task is available in the active tier, returns an explicit empty/wait result rather than handing out a lower-priority task.
4. **Coder submission and reviewer verdict**:
   - `submit_for_review(taskId, agentId, modelId, summaryNote)` transitions an `IN_PROGRESS` task to `IN_REVIEW` and notifies the UI and watching reviewer agents via SSE.
   - `approve_task(taskId, agentId, modelId, reviewNote)` verifies the caller is a configured `REVIEWER` model and the priority gate is clear, transitions `IN_REVIEW` to `DONE` (`progress_percent = 100`), and triggers tier-unlock checks.
   - `request_changes(taskId, agentId, modelId, feedbackNote)` transitions `IN_REVIEW` back to `TODO`, clears `reviewer_agent` and `reviewer_model_id`, records the feedback note in `TASK_EVENT`, and keeps the current priority tier active until a coder addresses the feedback and a reviewer approves.
5. **Mid-flight preemption (higher-priority task added or reopened)**: When a new task is created at priority `P(h)`—or a completed `P(h)` task is reopened—while lower-priority tasks (`priority_rank > P(h)`) exist in the same plan:
   - Inside the same write transaction, every lower-priority `IN_PROGRESS` task automatically transitions to `BLOCKED` with `blocked_reason = PREEMPTED_BY_HIGHER_PRIORITY` and logs a `PREEMPTED` event citing the higher-priority task ID.
   - Lower-priority tasks already in `IN_REVIEW` preserve their `IN_REVIEW` state (so submitted code is not lost), while the priority gate prevents reviewers from claiming or approving them until `P(h)` finishes.
6. **Automatic tier unlock and return to `TODO`**: When a reviewer approves (or an orchestrator/human cancels) the last remaining non-terminal task in tier `P(h)`:
   - The service recomputes the next active priority tier `P(next)`.
   - Inside the same write transaction, every task in `P(next)` with `status = BLOCKED` and `blocked_reason = PREEMPTED_BY_HIGHER_PRIORITY` automatically transitions back to `TODO` with `blocked_reason = NONE` (recording an `AUTO_UNBLOCKED` event).
   - Tasks with `blocked_reason = MANUAL` remain `BLOCKED` until explicitly unblocked.
   - The service emits a `tier.unlocked` SSE event so the UI unlocks the next lane immediately.
7. **Reporting progress**: A coder can report incremental progress (`0` to `100`) and notes only on an `IN_PROGRESS` task. If the task was preempted to `BLOCKED`, reporting progress returns `PriorityGateBlockedException` instructing the agent to switch to the active higher-priority tier.

## MCP server interface for AI agents

Expose all agent operations through CDI beans annotated with `@Tool` using `io.quarkiverse.mcp:quarkus-mcp-server-http` (available on `http://localhost:8080/mcp` and `/mcp/sse`).

### MCP tool catalog

| MCP tool name | Parameters | Behavior |
| --- | --- | --- |
| `list_models` | None | Returns enabled models from `MODEL_CATALOG`. |
| `list_projects` | None | Returns all projects with default blueprint IDs, active priority tiers, and completion percentages. |
| `create_project` | `name`, `description`, `orchestratorModelId`, `coderModelIds`, `reviewerModelIds`, optional `initialBlueprintTitle`, optional `initialBlueprintSummary`, optional `priorityLevels` (default `3`) | Creates a project, its project-level `TeamConfig`, and its default blueprint in one transaction. |
| `get_team_config` | `blueprintId` (or `projectId`) | Returns the effective `Orchestrator`, `Coder`, and `Reviewer` model assignments so the external agent harness knows which models to launch or route to. |
| `list_blueprints` | `projectId` | Returns all blueprints belonging to the project. |
| `create_blueprint` | `projectId`, `title`, `summaryMarkdown`, optional `priorityLevels` (default `3`), optional team override fields | Adds a blueprint under an existing project with optional per-blueprint model overrides. |
| `get_blueprint` | `blueprintId` | Returns the blueprint, effective `TeamConfig`, `priorityLevels`, active priority tier, tasks grouped by priority, lock status, and blocking task details. |
| `create_task` | `blueprintId`, `agentId`, `modelId`, `title`, `description`, `priority` (`P0`..`P(N-1)`) | Validates priority against `blueprint.priorityLevels()` and creates the task. Automatically moves running lower-priority `IN_PROGRESS` tasks to `BLOCKED` (`PREEMPTED_BY_HIGHER_PRIORITY`). |
| `claim_next_task` | `blueprintId`, `agentId`, `role` (`CODER` or `REVIEWER`), `modelId` | Validates `(role, modelId)` against effective `TeamConfig` and atomically claims the next eligible `TODO` (for `CODER`) or `IN_REVIEW` (for `REVIEWER`) task in the active priority tier. |
| `start_task` | `taskId`, `agentId`, `modelId` | Transitions a specific `TODO` task to `IN_PROGRESS` for an authorized `CODER` model if the priority gate allows it. |
| `report_task_progress` | `taskId`, `agentId`, `modelId`, `progressPercent`, `note` | Logs incremental coding progress (`0`–`100`) and appends a `TaskEvent`. Rejects progress on preempted/blocked tasks. |
| `submit_for_review` | `taskId`, `agentId`, `modelId`, `summaryNote` | Moves an `IN_PROGRESS` task to `IN_REVIEW` so a configured `REVIEWER` model can claim and review it. |
| `approve_task` | `taskId`, `agentId`, `modelId`, optional `reviewNote` | Validates an authorized `REVIEWER` model and active priority tier, marks `IN_REVIEW` as `DONE` (`100%`), unlocks the next tier if complete, and returns preempted tasks in the unlocked tier to `TODO`. |
| `request_changes` | `taskId`, `agentId`, `modelId`, `feedbackNote` | Validates an authorized `REVIEWER` model and moves `IN_REVIEW` back to `TODO` with review feedback. |
| `block_task` | `taskId`, `agentId`, `modelId`, `reason` | Marks an `IN_PROGRESS` task as `BLOCKED` (`MANUAL`) with an explanation note. |
| `cancel_task` | `taskId`, `agentId`, `modelId`, `reason` | Marks a task `CANCELLED`, triggering tier-unlock and auto-unblock checks. |
| `get_task_events` | `taskId` | Returns the chronological audit trail of orchestrator, coder, and reviewer updates for a task. |

### Minimal browser UI backend endpoints

To keep the Web Components UI simple without requiring the browser to speak MCP JSON-RPC, expose a minimal internal UI API under `/ui/api` backed by the exact same domain services:

- **Read and live stream**:
  - `GET /ui/api/models` — List available models in the catalog.
  - `GET /ui/api/projects` — List projects with team summaries, blueprint summaries, and active priority tiers.
  - `GET /ui/api/projects/{projectId}/blueprints` — List blueprints for a project.
  - `GET /ui/api/blueprints/{blueprintId}` — Full `BlueprintSnapshot` including effective `TeamConfig`, priority lanes, lock flags, and blocking tasks.
  - `GET /ui/api/tasks/{taskId}/events` — Task activity timeline.
  - `GET /ui/api/events` — Live SSE stream (`project.updated`, `team.updated`, `blueprint.updated`, `task.updated`, `task.progress`, `task.preempted`, `task.review_requested`, `tier.unlocked`).
- **Human controls from the browser**:
  - `POST /ui/api/models` and `PATCH /ui/api/models/{modelId}` — Add or enable/disable models in your local catalog.
  - `POST /ui/api/projects` and `PUT /ui/api/projects/{projectId}/team` — Create projects and choose the **Orchestrator** (single-select), **Coders** (multi-select), and **Reviewers** (multi-select).
  - `POST /ui/api/projects/{projectId}/blueprints`, `PATCH /ui/api/blueprints/{blueprintId}`, and `PUT /ui/api/blueprints/{blueprintId}/team-override` — Create blueprints, choose priority level counts, and configure or clear optional per-blueprint model overrides.
  - `POST /ui/api/blueprints/{blueprintId}/tasks` and `PATCH /ui/api/tasks/{taskId}/action` — Insert urgent tasks, cancel tasks, or manually unblock tasks directly from the dashboard.

## Web components UI architecture

Serve the frontend from `src/main/resources/META-INF/resources/` using native ES modules and standard Web Components (`customElements.define`) with scoped Shadow DOM styles and shared CSS custom properties.

### Component hierarchy

- `<dashboard-app>`: Top-level shell managing client-side state, SSE connection lifecycle, connection indicator, **Models** catalog modal, and error toasts.
- `<project-sidebar>`: Lists **Projects** with completion badges, active orchestrator pill, and a **New project** button.
- `<team-config-panel>`: Lets you select **1 Orchestrator** (radio/dropdown), **1+ Coders** (multi-select chips), and **1+ Reviewers** (multi-select chips) from `MODEL_CATALOG`. Displays at the project level with an optional **Apply as override for this blueprint** action (and **Reset blueprint to project defaults** button) inside each blueprint view.
- `<blueprint-header>`: Displays the active **Blueprint** title, summary, configured priority level count, overall progress bar, effective team pills, and an **Active priority gate** indicator. When a project has only its default blueprint, this view renders directly with a subtle **Add blueprint** action; when multiple blueprints exist, a compact blueprint-switcher bar appears automatically.
- `<priority-lane>`: Dynamically renders one lane per configured priority tier (`P0` through `P(N-1)`, defaulting to 3 lanes: `P0`, `P1`, `P2`):
  - The active tier displays an **Unlocked** badge.
  - Lower tiers display a **Locked by P0** (or current active tier) badge with visually muted cards and tooltips citing the blocking tasks.
- `<task-card>`: Displays task title, status pill (`TODO`, `IN_PROGRESS`, `IN_REVIEW`, `BLOCKED`, `DONE`, `CANCELLED`), `Preempted` badge when `blockedReason == PREEMPTED_BY_HIGHER_PRIORITY`, coder model/agent badge, reviewer model/agent badge, animated progress bar, and latest note.
- `<task-detail-drawer>`: Slide-over panel showing full task description, chronological `TASK_EVENT` feed (tagged by role and model), and human override actions.
- `<activity-feed>`: Live scrolling stream of MCP orchestrator, coder, and reviewer actions, preemption notices, and tier unlocks.

## Project directory structure

```text
ai-dashboard/
├── .editorconfig
├── build.gradle.kts
├── settings.gradle.kts
├── gradle/
│   └── wrapper/
├── src/
│   ├── main/
│   │   ├── java/com/aidashboard/
│   │   │   ├── domain/
│   │   │   │   ├── Priority.java
│   │   │   │   ├── AgentRole.java
│   │   │   │   ├── TaskStatus.java
│   │   │   │   ├── BlockedReason.java
│   │   │   │   ├── ModelDefinition.java
│   │   │   │   ├── TeamConfig.java
│   │   │   │   ├── Project.java
│   │   │   │   ├── OverviewPlan.java
│   │   │   │   ├── Task.java
│   │   │   │   ├── TaskEvent.java
│   │   │   │   ├── PlanSnapshot.java
│   │   │   │   ├── PriorityGateBlockedException.java
│   │   │   │   └── UnauthorizedModelRoleException.java
│   │   │   ├── persistence/
│   │   │   │   ├── SqliteInitializer.java
│   │   │   │   ├── TransactionRunner.java
│   │   │   │   ├── ModelCatalogRepository.java
│   │   │   │   ├── TeamAssignmentRepository.java
│   │   │   │   ├── ProjectRepository.java
│   │   │   │   ├── PlanRepository.java
│   │   │   │   └── TaskRepository.java
│   │   │   ├── service/
│   │   │   │   ├── ModelCatalogService.java
│   │   │   │   ├── TeamConfigService.java
│   │   │   │   ├── ProjectService.java
│   │   │   │   ├── PlanService.java
│   │   │   │   ├── TaskWorkflowService.java
│   │   │   │   └── DashboardEventBus.java
│   │   │   ├── mcp/
│   │   │   │   ├── ProjectMcpTools.java
│   │   │   │   ├── PlanMcpTools.java
│   │   │   │   └── TaskMcpTools.java
│   │   │   └── ui/
│   │   │       ├── UiModelResource.java
│   │   │       ├── UiDashboardResource.java
│   │   │       ├── UiEventStreamResource.java
│   │   │       └── dto/
│   │   └── resources/
│   │       ├── application.properties
│   │       ├── db/migration/
│   │       │   └── V1__initial_schema.sql
│   │       └── META-INF/resources/
│   │           ├── index.html
│   │           ├── styles/tokens.css
│   │           └── js/
│   │               ├── api-client.js
│   │               ├── event-store.js
│   │               └── components/
│   │                   ├── dashboard-app.js
│   │                   ├── project-sidebar.js
│   │                   ├── team-config-panel.js
│   │                   ├── plan-header.js
│   │                   ├── priority-lane.js
│   │                   ├── task-card.js
│   │                   ├── task-detail-drawer.js
│   │                   └── activity-feed.js
│   └── test/
│       ├── groovy/com/aidashboard/
│       │   ├── domain/PrioritySpec.groovy
│       │   └── service/
│       │       ├── TeamConfigSpec.groovy
│       │       ├── PriorityGateSpec.groovy
│       │       ├── PreemptionAndUnblockSpec.groovy
│       │       └── ConcurrentClaimSpec.groovy
│       └── java/com/aidashboard/
│           └── mcp/McpToolsIntegrationTest.java
└── AGENTS.md
```

## Implementation phases

1. **Scaffold Gradle and Quarkus with embedded SQLite and MCP**:
   - Initialize `.editorconfig` (`charset = utf-8`), `build.gradle.kts`, `settings.gradle.kts`, and Gradle Wrapper with the Quarkus BOM, Quarkus MCP Server BOM (`io.quarkiverse.mcp:quarkus-mcp-server-http`), `quarkus-rest-jackson`, `quarkus-agroal`, `quarkus-flyway`, and `org.xerial:sqlite-jdbc`.
   - Enforce UTF-8 encoding (`options.encoding = "UTF-8"`) and strict compiler flags (`-Werror`, `-Xlint:all`, `-parameters`) on all `JavaCompile` tasks (main and test) and UTF-8 on `Javadoc` tasks.
   - Configure `application.properties` for `./data/dashboard.db`, default priority level count (`3`), default model catalog seed entries, and an isolated SQLite database for `%test`.
   - Implement `V1__initial_schema.sql`, `SqliteInitializer` (WAL mode, foreign keys, busy timeout), and `TransactionRunner` (`BEGIN IMMEDIATE` for write transactions).
2. **Implement domain models, team configuration, and strict priority/review gating**:
   - Create immutable domain `record` types (`Priority`, `ModelDefinition`, `TeamConfig`, `Project`, `OverviewPlan`, `Task`, `TaskEvent`, `PlanSnapshot`) and enums (`AgentRole`, `TaskStatus`, `BlockedReason`), enforcing `0 <= priority.rank() < plan.priorityLevels()` with a default of `3` levels.
   - Implement `ModelCatalogService`, `TeamConfigService` (project defaults + optional per-plan overrides), `ProjectService` (auto-creating a default overview plan on project creation), `PlanService`, and `TaskWorkflowService` with role/model validation, `IN_REVIEW` approval gating, mid-flight preemption to `BLOCKED`, and automatic return to `TODO` when the higher tier completes.
   - Add unit and concurrency tests covering team overrides, unauthorized model/role rejections, `IN_REVIEW` gate enforcement, preemption/auto-unblock, and concurrent coder/reviewer `claimNextTask` calls.
3. **Implement Quarkus MCP tools and minimal UI HTTP/SSE layer**:
   - Implement `@Singleton` MCP tool beans (`ProjectMcpTools`, `PlanMcpTools`, `TaskMcpTools`) translating domain exceptions into clear MCP tool errors.
   - Implement `DashboardEventBus` and `/ui/api` model catalog, team config, dashboard read/write, and SSE endpoints.
   - Add integration tests exercising the MCP tools end-to-end and verifying SSE event publication.
4. **Build the Web Components local dashboard**:
   - Create `index.html`, shared CSS tokens, `api-client.js`, and `event-store.js` (SSE listener with automatic reconnect).
   - Build `<dashboard-app>`, `<project-sidebar>`, `<team-config-panel>`, `<plan-header>`, `<priority-lane>`, `<task-card>`, `<task-detail-drawer>`, and `<activity-feed>` so you can pick the **Orchestrator**, **Coders**, and **Reviewers** per project or per plan, choose the number of priority levels, and monitor live agent progress and review gates.
5. **Add local connection docs and verification helpers**:
   - Document local MCP client configuration snippets (pointing an orchestrator/harness at `http://localhost:8080/mcp`) and the `get_team_config` → `claim_next_task` → `submit_for_review` → `approve_task` workflow in `README.md`.
   - Add a `%dev` seed option so you can preview sample models, projects, plans, and priority lanes immediately on first launch.

## Verification plan

### Automated verification

Run `./gradlew clean build` (compiling all main and test Java sources in UTF-8 with `-Werror` and `-Xlint:all`) to verify:

- `TeamConfigTest`: Confirms project-level Orchestrator/Coder/Reviewer assignments inherit into plans, per-plan overrides replace only overridden roles, and unconfigured models fail with `UnauthorizedModelRoleException`.
- `PriorityGateTest`: Confirms lower-priority tasks fail with `PriorityGateBlockedException` while any higher-priority task is `TODO`, `IN_PROGRESS`, `IN_REVIEW`, or `BLOCKED`, confirms `submit_for_review` moves a task to `IN_REVIEW` without unlocking the next tier, and confirms `approve_task` (or `cancel_task`) on the last higher-priority task unlocks the next tier immediately.
- `PreemptionAndUnblockTest`:
  - Verifies adding a `P0` task while a `P1` task is `IN_PROGRESS` moves the `P1` task to `BLOCKED` with `blocked_reason = PREEMPTED_BY_HIGHER_PRIORITY`, while keeping any `P1` `IN_REVIEW` task preserved but locked from approval.
  - Verifies approving the `P0` task automatically returns the preempted `P1` task to `TODO` while leaving any `MANUAL` blocked `P1` task untouched.
- `ConcurrentClaimTest`: Launches parallel coder and reviewer threads calling `claimNextTask` on the same plan and asserts each eligible task is claimed at most once with zero SQLite lock failures.
- `McpToolsIntegrationTest`: Invokes the Quarkus MCP endpoints end-to-end as an MCP client and verifies tool discovery, team config lookup, role/model enforcement, strict gate error payloads, and state persistence.

### Manual local verification

1. Start the dashboard locally with `./gradlew quarkusDev`.
2. Open `http://localhost:8080` in your browser and verify the UI loads and connects to `/ui/api/events`.
3. Create a project in the UI, select an **Orchestrator** model, two **Coder** models, and a **Reviewer** model, and verify the default overview plan (`3` priority levels: `P0`, `P1`, `P2`) appears automatically.
4. Connect an MCP client (or MCP Inspector session) against `http://localhost:8080/mcp`:
   - Call `get_team_config` and verify it returns your selected orchestrator, coder, and reviewer models.
   - Call `create_task` to add a `P0` task and a `P1` task; verify **P1** displays as **Locked by P0**.
   - Attempt `claim_next_task` with a model not assigned as `CODER` and confirm the MCP tool rejects it.
   - Claim the `P0` task with an authorized `CODER` model, post progress (`50%`), and call `submit_for_review`; verify the card moves to `IN_REVIEW` and **P1** stays **Locked by P0**.
   - Claim the `P0` review with an authorized `REVIEWER` model and call `approve_task`; verify **P0** reaches `DONE` and **P1** unlocks live via SSE.
   - Claim the `P1` task as a `CODER`, then insert a new `P0` task; verify the running `P1` task transitions to `BLOCKED` (`Preempted`) and automatically returns to `TODO` once the new `P0` task is coded and approved.
