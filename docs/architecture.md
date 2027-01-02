# System architecture and workflow

This document illustrates how the local browser UI, Antigravity `/swarm` harness, lifecycle hooks, Quarkus MCP control plane, functional core, and embedded SQLite database interact at runtime.

## System architecture

Quarkus runs as a single local process on `127.0.0.1:8080` and serves four responsibilities:

- **Static Web Components UI** (`/`): Renders the dark/light dashboard using native ES modules and Shadow DOM with WCAG 2.2 AA/AAA and APCA-verified contrast tokens.
- **UI JSON and SSE API** (`/ui/api/*`, `/ui/api/events`): Serves project/blueprint snapshots, accepts human-in-the-loop actions, coordinates interactive Antigravity approval hooks (`/ui/api/harness/approvals/wait`, CSRF-protected `/{id}/decide`, and session rules), and pushes real-time updates to connected browsers over Server-Sent Events.
- **MCP Streamable HTTP server** (`/mcp`): Exposes all agent tools (`sync_available_models`, `create_project`, `get_blueprint`, `get_team_config`, `claim_next_task`, `report_task_progress`, `submit_for_review`, `approve_task`, `request_changes`, `request_user_input`, `get_model_telemetry`, and related tools).
- **Functional core and embedded SQLite persistence**: Pure immutable domain policies (`PriorityGatePolicy`, `TeamConfigPolicy`, `ObservabilityPolicy`) enforce strict priority gating, preemption, auto-unblocking, role authorization, and timing calculations inside serialized Narayana JTA + SQLite `IMMEDIATE` transactions (`WAL` mode with automatic shutdown checkpointing).

```mermaid
flowchart TB
    subgraph User["Local user"]
        Browser["Browser UI (Web Components, Dark/Light)"]
        Terminal["Antigravity CLI (/swarm)"]
    end

    subgraph Harness["Antigravity harness"]
        Coord["Swarm Coordinator / Orchestrator (e.g. gemini-pro-orchestrator-neon)"]
        Coder["Coder Worker (e.g. gemini-4-neon-high)"]
        Reviewer["Reviewer Worker (e.g. claude-opus-5-5-high)"]
        Hooks["Lifecycle Hooks (PreToolUse / PostToolUse / Stop)"]
        Bridge["scripts/antigravity-hook-bridge.py"]

        Terminal --- Coord
        Coord <-->|"Swarm board briefs and verdicts"| Coder
        Coord <-->|"Swarm board code reviews"| Reviewer
        Hooks -->|"stdin JSON / stdout decision"| Bridge
    end

    subgraph Quarkus["Quarkus local control plane (127.0.0.1:8080)"]
        Static["Static Web Components (/index.html, /js, /styles)"]
        UiApi["UI JSON API (/ui/api/*)"]
        HookApi["Harness Approval API (/ui/api/harness/approvals)"]
        Sse["SSE Stream (/ui/api/events)"]
        Mcp["MCP Streamable HTTP (/mcp)"]

        subgraph Shell["Imperative shell (Services)"]
            ProjSvc["ProjectService / BlueprintService / TeamConfigService"]
            TaskSvc["TaskWorkflowService / ModelCatalogService / ModelTelemetryService"]
            ApprSvc["HarnessApprovalService (interactive wait, session rules, CSRF)"]
        end

        subgraph Core["Functional core (Pure immutable rules)"]
            Gate["PriorityGatePolicy (gating, preemption, auto-unblock)"]
            TeamPol["TeamConfigPolicy (role and model authorization)"]
            Obs["ObservabilityPolicy (attention, coding/review durations, telemetry)"]
        end

        Tx["QuarkusTransactionBoundary (write lock + Narayana JTA)"]
        Jdbc["JDBC Stores (Jdbc*Store)"]
    end

    DB[("Embedded SQLite (WAL, IMMEDIATE, Flyway V1-V4, shutdown checkpoint)")]

    Browser -->|"GET /"| Static
    Browser <-->|"Projects, Blueprints, Teams, Allow/Deny approvals"| UiApi
    Sse -->|"Live SSE updates and (!) approval alerts"| Browser

    Coord <-->|"MCP JSON-RPC tools"| Mcp
    Bridge <-->|"POST /wait (allow/deny/ask) and /end"| HookApi

    Mcp --> ProjSvc
    Mcp --> TaskSvc
    UiApi --> ProjSvc
    UiApi --> TaskSvc
    HookApi --> ApprSvc

    ProjSvc --> Gate
    ProjSvc --> TeamPol
    ProjSvc --> Obs
    TaskSvc --> Gate
    TaskSvc --> TeamPol
    TaskSvc --> Obs

    ProjSvc --> Tx
    TaskSvc --> Tx
    Tx --> Jdbc
    Jdbc --> DB

    ProjSvc -.->|"Post-commit events"| Sse
    TaskSvc -.->|"Post-commit events"| Sse
    ApprSvc -.->|"harness.approval_pending / resolved"| Sse
```

## End-to-end `/swarm` workflow

In an Antigravity `/swarm` session, only the **coordinator** connects to the `ai-dashboard` MCP server. The coordinator acts as the MCP bridge—claiming tasks, relaying progress and structured work evidence, and submitting each Reviewer worker's independent verdict under that worker's pinned model ID—while Coder and Reviewer workers operate strictly inside your target repository.

```mermaid
sequenceDiagram
    actor Human
    participant UI as Browser UI
    participant Coord as Swarm Coordinator (Orchestrator)
    participant Dash as Quarkus Dashboard (MCP + SQLite)
    participant Coder as Coder Worker (Neon)
    participant Rev as Reviewer Worker (Claude)
    participant Hook as Antigravity Hook Bridge

    Human->>Coord: Start /swarm using ai-dashboard skill
    Coord->>Coord: Run agy models
    Coord->>Dash: MCP sync_available_models(harnessName, sourceId, models)
    Dash-->>UI: SSE model.updated (real models appear live)

    Coord->>Dash: MCP create_project + create_task (P0..P3, DRAFT)
    Dash-->>UI: SSE blueprint.updated + task.updated
    Coord-->>Human: Review blueprint, click Approve, then reply "go"

    Human->>UI: Click "Approve & start blueprint"
    UI->>Dash: POST /ui/api/blueprints/{id}/approve (DRAFT -> ACTIVE)
    Dash-->>UI: SSE blueprint.updated
    Human->>Coord: "go"

    loop For each active priority tier (P0 -> P1 -> ...)
        Coord->>Dash: MCP claim_next_task(role=CODER, modelId=Neon)
        Coord->>Coder: Brief task spec + acceptance criteria on board

        opt Interactive file-edit or command approval from Browser UI
            Hook->>Dash: POST /ui/api/harness/approvals/wait (long-poll)
            Dash-->>UI: SSE harness.approval_pending (Allow / Deny / Session rule banner)
            Human->>UI: Click "Allow once" or "Allow in workspace" (or "Deny")
            UI->>Dash: POST /ui/api/harness/approvals/{id}/decide (X-Dashboard-Token)
            Dash-->>Hook: {"decision": "auto_approve" | "deny" | "ask"}
            Dash-->>UI: SSE harness.approval_resolved
        end

        Coder-->>Coord: Edits complete + progress updates
        Coord->>Dash: MCP report_task_progress + submit_for_review (with evidence)
        Dash-->>UI: SSE task.review_requested (P1 stays locked)

        Note over Coord,Rev: Reviewer runs in parallel while Coder takes next P0 task
        Coord->>Dash: MCP claim_next_task(role=REVIEWER, modelId=Claude)
        Coord->>Rev: Brief changed files + test output on board
        Rev-->>Coord: Independent verdict (APPROVE or REQUEST CHANGES)

        alt Approved
            Coord->>Dash: MCP approve_task(modelId=Claude)
            Dash-->>UI: SSE task.updated (+ tier.unlocked when tier finishes)
        else Changes requested
            Coord->>Dash: MCP request_changes(feedback)
            Dash-->>UI: SSE task.updated (returns to TODO, gate stays closed)
        end
    end
```

## Related documentation

- [README.md](../README.md) — Setup, global MCP/skill/hook installation, and local run commands.
- [implementation-plan.md](implementation-plan.md) — Domain model, SQLite schema, and priority-gating specification.
- [workflow-plan.md](workflow-plan.md) — Human-in-the-loop lifecycle, intervention UX, and observability design.
