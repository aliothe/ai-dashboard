# Configure MCP access

## Single-user mode

Leave `DASHBOARD_MCP_CREDENTIALS` unset and connect without an authorization header. The dashboard accepts local CLI requests with a loopback host and peer. It rejects requests with `Origin` or `Sec-Fetch-Site` headers. Any process with loopback access can write projects and report agent identities. Sessions share the `local-unverified` identity. Keep this port private. The workflow service checks the team, role, model, priority, and claim for each applicable action.

## Authenticated mode

When you configure credentials, the server requires authentication for every client. An explicit empty JSON array (`[]`) denies all clients.

Use the Streamable HTTP endpoint at `http://127.0.0.1:8080/mcp`. Configure your MCP client to send the same `Authorization: Bearer <token>` header on every request, including requests that reuse the `Mcp-Session-Id` returned by initialization. A session belongs to the principal that initializes it.

## Configure credentials

Set `DASHBOARD_MCP_CREDENTIALS` to a JSON array in the dashboard process environment. You can also use the `dashboard.mcp.credentials` configuration property. Give each principal a unique token and a unique `principalId`. Generate at least 32 characters of bearer-token text for each token, and keep the values in your secret store. Use separate tokens for MCP, the operator UI, and harness hooks. Restart the dashboard after you change the credential configuration.

The following example grants a coordinator permission to maintain project resources, plan tasks as its configured Orchestrator model, and report on behalf of one Coder in one blueprint. Replace the example token and blueprint ID with your own values.

```json
[
  {
    "token": "replace-with-a-unique-secret-token",
    "principalId": "coordinator",
    "projectWrite": true,
    "actors": [
      {
        "agentId": "coordinator",
        "role": "ORCHESTRATOR",
        "modelId": "claude-opus-4"
      }
    ],
    "delegations": [
      {
        "blueprintId": "597bab45-1f30-4c79-9aa4-dfeaae8ab124",
        "agentId": "worker-coder",
        "role": "CODER",
        "modelId": "claude-sonnet-4"
      }
    ]
  }
]
```

- Set `projectWrite` to grant `sync_available_models`, `create_project`, and `create_blueprint`. Set it explicitly to `false` for other principals.
- Use `actors` to grant direct role and model access. Each actor uses its credential's `principalId` as its `agentId`. Creating, updating, or cancelling tasks as an Orchestrator and updating blueprints require direct Orchestrator access.
- Use `delegations` to grant coordinator access for a worker's exact blueprint, agent ID, role, and model ID. A grant can cover a `CODER` or `REVIEWER`. Give each worker a distinct agent ID.
- To grant a principal read access only, omit `actors` and `delegations` and set `projectWrite` to `false`.

## Relay worker actions

1. After the operator activates the blueprint, use the worker's agent ID, role, and model ID when you call `claim_next_task`. To start a particular Coder task, use `start_task` with that worker's agent and model IDs.
2. Save the returned `claimId` for the worker assignment. Include it with the same worker identity when you relay progress, submit evidence for review, or send a review decision. The dashboard verifies the active claim, effective blueprint team, and priority gate.
3. When you need to verify who performed or relayed an action, call `get_task_events`. For delegated actions, `agentId` identifies the worker and the `reporterId` field in `metadataJson` identifies the authenticated coordinator.
