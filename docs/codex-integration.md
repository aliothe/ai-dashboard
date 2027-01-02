# Codex integration plan and verification record

Use this record to decide whether to enable Codex alongside Antigravity.
Keep workflow transitions in the existing transactional services and priority policies.
Keep native approval rules and external Bubblewrap isolation enabled throughout testing.

## Baseline on 2026-12-31

The source snapshot comes from `feature/codex` at
`4e74cb320e110198e823c47c3e4acb10822d156199f4f0ec793560830b02bca7`.
The original checkout also contains the untracked handover `CODEX-INTEGRATION.md`.

| Check | Result |
| --- | --- |
| Offline build before changes | 47 tests passed across 11 suites |
| Offline build with expanded MCP checks | 48 tests passed across 11 suites |
| Python bridge contract | Four tests passed with synthetic payloads and mocked HTTP |
| Test database | Quarkus startup logs confirm `./build/test-dashboard.db` in the temporary copy |
| Runtime | OpenJDK 25.0.5.1, Gradle 9.9.4, Quarkus 3.40.2 |
| Harness availability | Neither `codex` nor `agy` was on the test process's search path |
| Isolation | Bubblewrap 0.11.1 failed to create a user namespace. The maintainer supplied the outer Codex wrapper separately. |

The Gradle wrapper couldn't create a lock in the read-only distribution cache.
The build used the cached matching Gradle executable, a temporary Gradle user home,
a read-only dependency cache, and a random test HTTP port. Each build started
with a fresh build directory. No test used the live dashboard.

### Repeat the baseline

1. Create a private temporary directory. Copy only `src`, `scripts`, `gradle`,
   `gradlew`, `build.gradle.kts`, `settings.gradle.kts`, and `gradle.properties` into it.
2. In that directory, use a clean environment with Java 25, approved Gradle
   dependencies, and no external datasource overrides. Set `QUARKUS_HTTP_TEST_PORT=0`.
3. With the distribution and dependencies cached, run `./gradlew --offline --no-build-cache build`.
4. Check the XML reports under `build/test-results/test` for failures, skipped
   tests, and the SQLite initialization path.
5. Run `python3 -B -m unittest discover -s src/test/python -v` separately.
   Gradle doesn't run these tests.

## Transport verification

The Quarkus tests use REST Assured with MCP version `2025-03-26`.
They check the session header, HTTP 202 for `notifications/initialized`, discovery
of the 22 expected tool names, object input schemas, and catalog reads in two
independent sessions. The existing workflow test covers mutations and errors
against disposable data. The Python tests check bridge decisions, timeout fallback,
passive tracking, and cleanup by tool call or conversation.

These checks don't exercise a real harness, negotiated Codex compatibility,
native permission prompts, or nested isolation. Keep the existing transport
until a real client test identifies a specific incompatibility.

### P0 runtime check on 2026-12-31

The current session reports Codex version `0.180.0` in its runtime metadata.
Neither CLI is on the command environment's search path. The default shell
tool fails during Bubblewrap namespace creation before the command starts.
The outer command environment reports Bubblewrap `0.11.1` and no dedicated
mounts for the existing `config.toml` and `skills` paths.

The initial check covered direct Streamable HTTP requests only. See the
[revised runtime verification](#native-codex-verification) for the later native test.

### Local isolation boundaries

The maintainer launches both harnesses with Bubblewrap. The following observations
apply to the supplied Codex script. Verify the Antigravity script separately.

- The outer script shares the launcher's network namespace. Loopback can serve
  local MCP clients, but a loopback address alone cannot identify the operator.
  Keep operator authorization separate from MCP and hook reporting.
- The script mounts the working directory read-write. When you launch Codex
  in this checkout, the default database location under `data/` falls inside
  that mount. Keep live SQLite state, including WAL and shared memory files,
  outside all workspace and extra mounts. Use disposable state for tests.
- The script mounts `CODEX_HOME` read-write and overlays selected existing
  paths read-only. In the outer command environment, the existing `config.toml`
  and `skills` resolved to the writable parent mount without dedicated mounts.
  The Gradle cache mount was read-only. Reconcile the effective launch command
  and mount table before relying on file protection. These metadata checks
  establish neither effective write access nor the cause of the discrepancy.
- The wrapper clears the environment and selectively restores variables.
  A dashboard credential exported by the parent shell won't automatically
  reach Codex. Keep operator credentials outside the agent environment.
- The script requests `workspace-write` and `on-request`. The observed namespace
  error occurred while starting an additional sandbox. Verify normal sandboxed
  tool execution separately from the outer launch and from MCP connectivity.
  The approved outer commands used for the build don't verify nested isolation.

See the [Bubblewrap options](https://github.com/containers/bubblewrap/blob/main/bwrap.xml)
and [Codex Linux sandbox requirements](https://developers.openai.com/codex/agent-approvals-security/).

### Complete the runtime check

1. On the intended Linux host, record the CLI versions and review the protected
   wrapper, native policies, and mount configuration. Keep the host home, unrelated
   projects, live database, and operator credentials outside the worker environment.
2. Use the existing Bubblewrap launcher. Verify workspace access and protected
   mounts without starting another sandbox. Keep native approval policies enabled.
3. Start a separate packaged dashboard on a dedicated loopback port with an
   absolute temporary SQLite URL and development seeding disabled. Verify the
   effective path and port in the startup log before connecting a client.
4. Create a synthetic project and draft blueprint through the isolated operator UI.
   Expose only the required MCP capability to the client. A client tool filter
   alone doesn't establish server authorization.
5. Using a protected temporary [Codex MCP configuration](https://developers.openai.com/codex/mcp/),
   check discovery, `list_models`, `list_projects`, `get_blueprint`, and
   `get_team_config`. Check an invalid synthetic identifier and reconnect.
6. Record the negotiated protocol, tool result shapes, redacted errors, and
   observed approval behavior. Stop the disposable instance and retire test state.
7. Review the evidence before enabling agent writes. Keep this gate open if
   either sandbox layer or client connectivity remains unverified.

## Subsequent approval gates

| Stage | Acceptance criteria |
| --- | --- |
| 2. Workflow authority | Authenticate operator and agent actions, preserve explicit coordinator delegation, restrict immediate activation, and reject superseded claims and unauthorized review decisions. |
| 3. Model catalog | Scope synchronization by source, preserve existing assignments and telemetry, and verify both synchronization orders. |
| 4. Supervised workflow | Separate shared skill content and harness briefs. Test human approval, rejection, revision, preemption, recovery, and sibling blueprint isolation with both harnesses. |
| 5. Managed execution | Correlate separate worker invocations with claims, isolate review snapshots, and distinguish independent verification from agent reports. |
| 6. Observability | Record sanitized observations with provenance, deduplicate events, recover after SSE disconnects, and identify gaps. |
| 7. Optional app-server | Require a documented need and version-specific tests for approval, interruption, disconnect, and recovery before adopting a protocol client. |

For each gate, record the changes, evidence, remaining limitations, and operator
decision. Keep Antigravity's coordinator workflow in the regression suite.

## Stage 2 progress on 2026-12-31

Both MCP creation tools reject immediate activation before invoking the draft
creation service overloads. The operator UI retains its existing controls.
The task service checks the assigned worker ID, model ID, and task state
inside the mutation transaction. Each new submission requires a review claim
from a worker ID distinct from the coder. Human review overrides and
Orchestrator intervention remain separate.

The isolated offline build passed 52 tests across 11 suites with no skips.
Four Python bridge tests passed separately. The regression cases cover both
creation tools, unclaimed review, self-review by reported ID, released claims,
a replacement worker, and a model switch between eligible models.

## Stage 2 recovery on 2027-01-01

The branch uses separate [operator and hook credentials](operator-access.md),
[authenticated MCP principals](coordinator-access.md), and persistent
[claim IDs](claims.md). When a coordinator relays a task event, inspect
`metadataJson.reporterId` alongside the worker identity. These fields describe
the configured delegation. They cannot establish which process ran a model.

The isolated build uses the Quarkus platform version of the Vert.x annotations
and keeps `-Werror` and `-Xlint:all` enabled. The clean build passed 60 JVM tests
and the Python bridge passed nine tests. Dev mode and the packaged application
served authenticated browser, project API and MCP initialization requests on
disposable SQLite state. Missing credentials returned HTTP 401. Automatic
repair stayed off for startup and upgrade verification.

## Single-user mode and P0 verification

The operator released three legacy assignments after restoring the database.
New claims accepted progress reports and review submissions. Independent review
approved the operator, delegation, and persistent claim changes.

For [single-user access](coordinator-access.md), the dashboard trusts processes
that can reach loopback. Local reports cannot establish worker identity.
Configure bearer credentials to verify MCP clients and a separate operator
secret to restrict operator actions. Hook credentials remain mandatory.

The isolated test run passed 64 JVM tests with no skips. The workflow tests
cover competing claims, operator release, restart, and recovery after approval.
For draft execution, delayed coder updates, and self-review attempts, the tests
compare task state and history and check that the event publisher receives no
notifications. These assertions cover the publisher boundary, not a browser stream.

Direct HTTP initialization, discovery of 22 tools, reads, and task updates
succeeded on the live board.

## Native Codex verification

On 2027-01-01, the existing Bubblewrap 0.11.1 environment exposed Codex CLI
0.180.0 through its installed binary path. The workspace and Codex home were
writable. The existing `config.toml` and `skills` mounts were read-only.
The live database directory was absent from the filesystem and mount table.

The interactive session had no registered dashboard tools. To exercise the
native client, the test started `codex app-server --listen stdio://` with
a temporary home, a separate MCP configuration, and an ephemeral thread
using `workspace-write` and `on-request`. The packaged dashboard used a
random loopback port and temporary SQLite file with development seeding
and automatic repair disabled. The test checked the port and database
path in the startup log before connecting.

- `mcpServerStatus/list` returned 22 tools on each of two client starts.
- `mcpServer/tool/call` listed models and projects, created a project,
  read the default blueprint and team, and created a P0 task.
- An invalid blueprint ID and an attempt to start a draft task returned
  tool errors. After the disposable operator API approved the blueprint,
  the native client started the task and received a claim ID.
- A fresh client process read the same project, used the existing claim
  to report 40% progress, and submitted the task for review.

Both clients and the disposable server stopped after the test. The test
used direct native tool calls without a model turn. It did not exercise
interactive approval prompts or capture the negotiated wire version.
The existing launcher and user configuration remained unchanged.

## P1 catalog and workflow verification

### Model synchronization

The V7 upgrade test starts with a V6 catalog, a selected team, and recorded
work. It compares assignments and telemetry before and after the migration
and subsequent syncs. Tests cover both synchronization orders, a vendor
label shared across sources, a second account, collisions with manual entries,
and missing models. Empty and invalid lists leave rows and events unchanged.
The legacy replacement flag only affects missing entries from the caller's
reported harness and source. These labels describe provenance supplied by
the client. They don't authenticate the client.

### Codex

To repeat the protocol test from a packaged build, run the following command
inside the existing launcher environment. If the binary isn't on your search
path, supply its absolute path.

```bash
python3 scripts/verify-codex-lifecycle.py \
  --codex "$(type -P codex)" \
  --jar build/quarkus-app/quarkus-run.jar
```

Codex CLI 0.180.0 discovered 22 tools on both client starts. The test verified
draft rejection, activation, self-review rejection, requested changes, fresh
claims, stale update rejection, resubmission, and priority unlock. An urgent
task preempted lower priority work while a sibling blueprint and a separate
project continued. A synthetic operator answered the blocked task. The second
client resumed its claim and finished the review cycle.

The script uses native MCP calls with synthetic role identities and a disposable
operator API. It tests the workflow protocol. It doesn't run model inference,
verify the quality of an independent review, or exercise interactive prompts.

### Antigravity

The Codex launcher environment doesn't expose the Antigravity executable.
The native Antigravity lifecycle remains unverified. To perform the supervised
check, use an independent disposable instance and a dedicated workspace.

1. Start the packaged application with an empty temporary database, development
   seeding disabled, and a dedicated loopback port. Confirm both the port and
   the database path in the startup log.
2. In the disposable workspace, configure a distinct MCP server name and URL
   for that instance. Disable the live server in the test session. Verify the
   endpoint with `/mcp` and confirm that `list_projects` returns no projects.
3. Select actual Antigravity models, start a swarm, and use **Copy Antigravity
   brief**. Create a draft with P0 and P1 work, a sibling blueprint, and a
   separate project. Confirm that starting draft work fails.
4. Approve the fixtures. Start sibling and separate project work. Request
   changes on the primary P0 submission with a distinct reviewer. Confirm
   that P1 remains locked until the coder resubmits and the reviewer approves.
5. Start P1 and add an urgent P0. Confirm that P1 stops, stale results fail,
   and the unrelated claims still accept progress. Request operator input on
   P0 and answer through the disposable UI.
6. Reacquire the task and interrupt the client. Resume with its current claim
   or release and reacquire if you lost it. Complete P0 and then P1. Record the
   CLI version, event timeline, test results, and any failures without claim IDs.
7. Stop the disposable instance and remove the test server registration.
