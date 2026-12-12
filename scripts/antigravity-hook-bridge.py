#!/usr/bin/env python3
"""
Passive Antigravity lifecycle hook bridge for the local AI agent progress dashboard.

Listens to PreToolUse, PostToolUse, and Stop hook payloads on stdin and reports
pending file edits or commands to http://127.0.0.1:8080/ui/api/harness/approvals
so the dashboard highlights when Antigravity is waiting for user approval.

Prints {"decision": "ask"} on PreToolUse (respecting Antigravity's Always Allow cache)
and {} on PostToolUse/Stop, exiting 0 and failing open silently if the dashboard is
not running.
"""

import json
import os
import sys
import urllib.request

BASE_URL = os.environ.get("AI_DASHBOARD_URL", "http://127.0.0.1:8080").rstrip("/")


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


def post_json(path: str, payload: dict) -> None:
    data = json.dumps(payload).encode("utf-8")
    req = urllib.request.Request(
        f"{BASE_URL}{path}",
        data=data,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req, timeout=1.0) as resp:
        resp.read()


def main() -> None:
    hook_name = ""
    tool_name = ""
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
            post_json(
                "/ui/api/harness/approvals/start",
                {
                    "toolCallId": tool_call_id,
                    "conversationId": conversation_id,
                    "toolName": tool_name,
                    "target": target,
                    "workspacePath": workspace_path,
                    "modelName": model_name,
                },
            )
        elif hook_name == "PostToolUse" and tool_call_id:
            post_json("/ui/api/harness/approvals/end", {"toolCallId": tool_call_id})
        elif hook_name == "Stop" and conversation_id:
            post_json("/ui/api/harness/approvals/end", {"conversationId": conversation_id})
    except Exception:
        # Fail open silently so hooks never interfere with Antigravity execution.
        pass
    if hook_name == "PreToolUse":
        # ask_question is itself a user prompt; allow it without double-prompting.
        decision = "allow" if tool_name == "ask_question" else "ask"
        print(json.dumps({"decision": decision}))
    else:
        print("{}")


if __name__ == "__main__":
    main()
