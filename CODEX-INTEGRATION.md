# AI Dashboard — Codex integration handover

## Context and objective

Repository: https://github.com/aliothe/ai-dashboard

The existing Quarkus application is a development control plane used with Antigravity. The maintainer wants to add Codex as a second supported execution harness, retaining Antigravity compatibility. The goal is useful AI autonomy without surrendering engineering control: persistent plans, visible execution, human approval, independent verification and least privilege.

This handover summarizes a design discussion, not an audited specification of the current code. Inspect the repository and verify all assumptions before proposing changes.

## First task: investigation and planning only

Read the README, repository instructions, skills, MCP tools, Java implementation, persistence model, UI, tests, scripts and Antigravity hooks. Identify actual harness-specific dependencies and existing extension points. Do not modify source files, configuration, database schemas or live dashboard state during this initial investigation. Present a staged plan and wait for explicit human approval. After approval, persist the plan in the repository or dashboard as agreed with the maintainer.

## Existing capabilities to preserve

The prior discussion identified Streamable HTTP MCP communication, persistent projects/blueprints/tasks, orchestrator/coder/reviewer roles, server-enforced priority gates, review requirements, blueprint approval, preemption/unblocking, SQLite persistence, SSE dashboard updates and model metrics. Verify these against the current branch. Preserve existing behavior and server-side invariants; do not replace them with prompt-only instructions.

## Candidate integration scope

1. Verify Codex CLI connectivity to the existing MCP endpoint using a disposable test project/database. Determine whether protocol or backend changes are actually required.
2. Separate portable workflow instructions from Antigravity-specific and Codex-specific instructions where beneficial. Investigate AGENTS.md and SKILL.md discovery and packaging. Avoid unnecessary duplication and preserve existing Antigravity workflows.
3. Investigate model discovery and worker dispatch. Compare supported Codex subagents, model-pinned CLI processes, and structured noninteractive execution. Do not assume equivalence to `agy models` or `/swarm`.
4. Investigate approval and lifecycle integration. Compare supported Codex hooks, structured CLI events, and app-server protocol. Determine which events are observable, which approvals can be mediated, and what cannot be reliably captured. Verify against installed Codex version and official docs.
5. Propose a minimal end-to-end integration first; treat deeper app-server integration as a separately justified milestone. Keep the dashboard as the workflow authority.
6. Test a complete blueprint/task/review lifecycle, including rejected approvals, priority gates, failures, interruption, recovery and Antigravity regression coverage.

## Observability and auditability

Distinguish agent intent, agent-reported progress, independently observed execution, and verification results. Consider a harness-neutral event model for agent/session lifecycle, task claims, tool calls/results, approval requests/decisions, workspace changes, tests and reviews. Prefer trustworthy runtime instrumentation over self-reported events. Investigate an append-only event journal only if warranted by existing architecture. Correlate events with project, blueprint, task, agent, session and invocation IDs where available. Redact secrets and sensitive tool arguments/results. Make missing events and uncertainty visible; do not imply access to hidden model reasoning. Preserve SSE-based live visualization where appropriate.

## Security requirements

- Maintainer runs agents on Linux under external Bubblewrap filesystem isolation, in addition to native agent sandbox and approval policy. Preserve that boundary; do not silently disable sandboxing or request broader access to solve compatibility issues.
- Host home, credentials and unrelated projects must not be exposed. Configuration, global instructions, skills, hooks and security policies should be protected from agent writes. Authentication/state access must be minimized. The previously discussed wrapper is untested and not security-audited; verify nested sandbox behavior separately.
- MCP servers outside the sandbox are independent capabilities. Enforce authorization and workflow invariants server-side; do not trust agent-supplied identity alone. Consider session identity, least privilege and unauthorized tool calls. Do not expose secrets in telemetry.
- Human approval remains authoritative. Fail closed for protected operations if authorization cannot be verified. No silent bypasses, commits, pushes or unrelated changes.
- Use isolated branches/worktrees and disposable test state. Do not alter live project data for integration tests without explicit approval.

## Engineering principles

Correctness and understanding take precedence over speed. Follow existing project conventions and modern Java/Effective Java practices. Prefer small, cohesive changes, avoid speculative abstractions, and preserve backward compatibility. Tests should verify observable behavior and security invariants. Record decisions, blockers, changes and validation results at each milestone. Stop at agreed approval gates. No commit or push without explicit permission.

## Acceptance criteria (to refine after inspection)

- Codex can connect to the existing dashboard and complete an approved test blueprint lifecycle.
- Antigravity remains supported without regression.
- Server-side priority, review and approval gates remain enforced, including negative tests.
- Harness-specific behavior is isolated where justified, with no unnecessary rewrite.
- The dashboard accurately distinguishes observed runtime events from agent claims, with limitations documented.
- Setup, supported Codex versions/features, security boundaries and verification steps are documented.
- The maintainer can inspect the plan, changes, tests and outstanding issues before approving subsequent stages.

## References

- https://github.com/openai/codex
- https://developers.openai.com/blog/codex-as-a-platform
- https://developers.openai.com/blog/run-long-horizon-tasks-with-codex
- https://developers.openai.com/learn/docs-mcp

Use the official OpenAI documentation MCP server (https://developers.openai.com/mcp) if configured. Verify current capabilities rather than relying on this handover's tentative proposals.
