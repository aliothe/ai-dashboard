#!/usr/bin/env python3
"""
Antigravity lifecycle hook bridge for the local AI agent progress dashboard.

Listens to PreToolUse, PostToolUse, and Stop hook payloads on stdin and connects
to http://127.0.0.1:8080/ui/api/harness/approvals:

- On PreToolUse (interactive mode, default): long-polls /wait so you can click
  Allow, Allow in workspace (session), Deny, or Terminal directly in the Web UI.
  When no browser is open or Web approvals are toggled OFF, the dashboard returns
  {"decision": "ask"} immediately (<5ms) so Antigravity prompts in the terminal.
- Set AI_DASHBOARD_INTERACTIVE=0 for passive banner-only mode.
- Always fails open to {"decision": "ask"} on PreToolUse (and {} on PostToolUse
  or Stop) if the dashboard is offline or unreachable.
"""

import json
import os
import sys
import urllib.request

BASE_URL = os.environ.get("AI_DASHBOARD_URL", "http://127.0.0.1:8080").rstrip("/")
INTERACTIVE = os.environ.get("AI_DASHBOARD_INTERACTIVE", "1").strip().lower() not in ("0", "false", "no")
try:
    WAIT_SECONDS = max(5, min(300, int(os.environ.get("AI_DASHBOARD_WAIT_SECONDS", "120"))))
except ValueError:
    WAIT_SECONDS = 120


def extract_target(tool_name: str, args: dict) -> str:
    if not isinstance(args, dict):
        return ""
    questions = args.get("questions")
    if isinstance(questions, list) and questions:
        first = questions[0]
        if isinstance(first, dict) and isinstance(first.get("question"), str):
            text = first["question"].strip()
            return text if len(text) <= 140 else text[:137] + "..."
    for key in (
        "Path",
        "path",
        "TargetFile",
        "targetFile",
        "target_file",
        "FilePath",
        "filePath",
        "file_path",
        "CommandLine",
        "commandLine",
        "command_line",
    ):
        val = args.get(key)
        if isinstance(val, str) and val.strip():
            text = val.strip()
            return text if len(text) <= 140 else text[:137] + "..."
    return tool_name


def post_json(path: str, payload: dict, timeout_seconds: float) -> dict:
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        f"{BASE_URL}{path}",
        data=data,
        headers={"Content-Type": "application/json", "Accept": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=timeout_seconds) as resp:
        body = resp.read().decode("utf-8").strip()
        return json.loads(body) if body else {}


def main() -> None:
    hook_name = ""
    tool_name = ""
    decision_payload = None
    try:
        raw = sys.stdin.read()
        if not raw.strip():
            print("{}")
            return
        event = json.loads(raw)
        hook_name = event.get("hookEventName", "")
        conversation_id = event.get("conversationId", "") or ""
        workspace_path = event.get("cwd", "") or ""
        if not workspace_path:
            workspaces = event.get("workspacePaths") or []
            if workspaces:
                workspace_path = str(workspaces[0])
        model_name = event.get("modelName", "") or ""
        tool_call = event.get("toolCall") or {}
        tool_call_id = tool_call.get("id", "") or ""
        tool_name = tool_call.get("name", "") or ""

        if hook_name == "PreToolUse" and tool_call_id and tool_name:
            target = extract_target(tool_name, tool_call.get("args") or {})
            payload = {
                "toolCallId": tool_call_id,
                "conversationId": conversation_id,
                "toolName": tool_name,
                "target": target,
                "workspacePath": workspace_path,
                "modelName": model_name,
                "waitSeconds": WAIT_SECONDS,
            }
            if tool_name == "ask_question" or not INTERACTIVE:
                post_json("/ui/api/harness/approvals/start", payload, timeout_seconds=1.5)
            else:
                result = post_json(
                    "/ui/api/harness/approvals/wait",
                    payload,
                    timeout_seconds=float(WAIT_SECONDS + 5),
                )
                decision = str(result.get("decision", "")).strip().lower()
                if decision == "allow":
                    decision = "auto_approve"
                if decision in ("auto_approve", "deny", "ask"):
                    out = {"decision": decision}
                    reason = str(result.get("reason", "")).strip()
                    if reason:
                        out["reason"] = reason
                    decision_payload = out
        elif hook_name == "PostToolUse" and tool_call_id:
            post_json("/ui/api/harness/approvals/end", {"toolCallId": tool_call_id}, timeout_seconds=1.5)
        elif hook_name == "Stop" and conversation_id:
            post_json("/ui/api/harness/approvals/end", {"conversationId": conversation_id}, timeout_seconds=1.5)
    except Exception:
        # Fail open cleanly so hooks never break Antigravity execution.
        pass

    if hook_name == "PreToolUse":
        if decision_payload is not None:
            print(json.dumps(decision_payload))
        else:
            fallback = "allow" if tool_name == "ask_question" else "ask"
            print(json.dumps({"decision": fallback}))
    else:
        print("{}")


if __name__ == "__main__":
    main()
