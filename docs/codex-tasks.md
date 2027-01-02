# Codex integration alongside Antigravity

Use this list with the approved blueprint `e8639e65-0f05-47d6-ac5d-339a303a5464` in **ai dashboard improvements**. Confirm the effective team before creating tasks. As the authorized Orchestrator, check for existing tasks before each creation and skip duplicates. Use each heading as the title and the paragraph beneath it as the description. Leave tasks unclaimed.

For each milestone, use disposable data outside repositories and agent mounts. Keep the existing Bubblewrap launcher and native approvals. Record evidence and blockers in `docs/codex-integration.md` and stop for operator review. Do not commit or push.

## P0

### Verify native Codex MCP connectivity using the existing Bubblewrap launcher

Record the installed CLI versions and effective protected mounts. Use the existing launcher to verify tool discovery, read operations, task operations, errors, and reconnection on a disposable instance. Skip nested sandbox tests. Record any blockers without relaxing isolation.

### Separate operator permissions from agent reporting

Define local operator, agent and hook permissions. Verify that only the operator can activate drafts, change teams, override reviews or decide protected approvals. Preserve explicit denial and terminal fallback where supported.

### Record authenticated coordinator delegation

Bind each reporting session to a trusted principal. Scope Antigravity coordinator delegation to assigned workers and roles. Verify that audit records distinguish the reporter and worker and that unauthorized calls leave state unchanged.

### Bind worker mutations to persistent claim IDs

Issue a fresh claim ID on coding start, coding claim and review claim. Validate it transactionally on worker mutations. Cover release, preemption, resubmission, restart and reassignment with reused worker and model IDs. Update MCP contracts and coordinator instructions.

### Verify workflow gates under concurrency and interruption

Test draft rejection, competing claims, delayed results, self-review, human intervention and recovery. Confirm rejected mutations produce no task, history or SSE changes. Record the results for operator review.

## P1

### Isolate model synchronization by harness and source

Preserve assignments and historical metrics through migration. Test colliding native IDs, both synchronization orders, stale availability and discovery failures. Update team selectors and remove global replacement from normal agent setup.

### Separate shared workflow instructions and harness briefs

Keep one protected skill entry point. Separate Antigravity swarm delegation from Codex model selection and native approvals. Verify copied briefs use the correct blueprint, team, claim contract and harness.

### Run supervised lifecycles in both harnesses

Use independent disposable fixtures. Verify approval, changes requested, resubmission, independent review, priority unlock, urgent preemption, human input, interruption, recovery and sibling isolation. Record evidence separately for each harness.

## P2

### Evaluate isolated coding and review invocations

Compare native subagents and separately launched model-selected processes. Verify distinct contexts, read-only review snapshots and cancellation on preemption. Correlate invocations with claims and bind verdicts to a submission revision.

### Capture independent verification results

Run approved checks against the submitted revision. Preserve command identity, exit status and sanitized counts separately from worker claims. Test failed and interrupted runs and changed submissions.

### Show event provenance and recover missing activity

Correlate workflow, runtime, operator and verification events. Redact before storage or publication. Test duplicate delivery, interrupted streams and SSE reconnect. Document retention and add bounded persistence only if task history is insufficient.

### Assess app-server approval mediation

Compare version-tested native prompts, hooks and app-server requests. Document coverage, timeouts, disconnects and fail-closed requirements. Record a recommendation and obtain separate approval before implementation.
