# Configure dashboard operator access

The dashboard listens on `127.0.0.1:8080` by default. Configure a separate secret
for each credential and provide them through your local environment or secret
manager.

| Environment variable | Used by |
| --- | --- |
| `DASHBOARD_OPERATOR_SECRET` | Optional sign-in for browser and operator API clients using HTTP Basic authentication with username `operator` |
| `DASHBOARD_HOOK_SECRET` | Optional bearer secret for the Antigravity hook lifecycle API (omit for single-user local mode) |
| `DASHBOARD_MCP_CREDENTIALS` | Dashboard server for the JSON array of MCP client credentials |

## Open the dashboard

Open `http://127.0.0.1:8080/`. By default, you can use the browser and operator API
without signing in. The server checks the loopback address, host, and browser
origin. Any local process with loopback access can perform operator actions,
including approving requests. The Bubblewrap launcher shares the host network
unless you isolate it separately.

To require sign-in, set `DASHBOARD_OPERATOR_SECRET` before starting the server.
Use the username `operator` and your secret in the browser or send HTTP Basic
credentials with API requests.

For write requests, also send `X-Dashboard-Request: 1`. When you change harness approval
settings or resolve or dismiss an approval, send `X-Dashboard-Token` with the
`csrfToken` from `GET /ui/api/harness/approvals/settings`. The browser UI sends
these headers for you.

## Connect the Antigravity hook

For single-user local access, leave `DASHBOARD_HOOK_SECRET` and
`AI_DASHBOARD_HOOK_SECRET_FILE` unset. The server verifies that hook requests
arrive over loopback without browser `Origin` or `Sec-Fetch-Site` headers.

To optionally require bearer authentication on the hook lifecycle API:

1. Set `DASHBOARD_HOOK_SECRET` in the dashboard server's environment.
2. In the Antigravity environment, set `DASHBOARD_HOOK_SECRET` or point
   `AI_DASHBOARD_HOOK_SECRET_FILE` to a UTF-8 file containing the same secret
   on a single line (printable ASCII characters without spaces).
3. If you change the dashboard port, set `AI_DASHBOARD_URL` to its loopback
   origin. The bridge defaults to `http://127.0.0.1:8080` and accepts the loopback
   hosts `127.0.0.1`, `localhost`, and `[::1]`. It connects directly and
   rejects redirects.

When the bridge cannot reach or authenticate to the dashboard, regular pre-tool
approvals fall back to the terminal prompt. The harness still handles
`ask_question` directly.

## Connect MCP clients

For single-user access, leave `DASHBOARD_MCP_CREDENTIALS` unset and omit
the authorization header. To require bearer tokens, follow the
[MCP configuration guide](coordinator-access.md).

If you configure both `DASHBOARD_OPERATOR_SECRET` and `DASHBOARD_HOOK_SECRET`
with the same value, the server rejects both credentials.
