"""Check the Antigravity bridge contract with synthetic events and no HTTP traffic."""

import io
import json
from pathlib import Path
import runpy
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from urllib.error import HTTPError
from urllib.request import build_opener


BRIDGE = Path(__file__).resolve().parents[3] / "scripts" / "antigravity-hook-bridge.py"
BASE = "http://127.0.0.1:8080/ui/api/harness/approvals"


class AntigravityBridgeTest(unittest.TestCase):
    def invoke(self, event="PreToolUse", tool="run_command", interactive=True, reply=None, overrides=None, sends=True):
        payload = {
            "hookEventName": event,
            "conversationId": "conversation-1",
            "cwd": "/workspace",
            "modelName": "fixture",
            "toolCall": {"id": "call-1", "name": tool, "args": {"CommandLine": "echo test"}},
        }
        env = {
            "AI_DASHBOARD_INTERACTIVE": "1" if interactive else "0",
        }
        env.update(overrides or {})
        with patch.dict("os.environ", env, clear=True), \
                patch("sys.stdin", io.StringIO(json.dumps(payload))), \
                patch("sys.stdout", new_callable=io.StringIO) as stdout, \
                patch("urllib.request.OpenerDirector.open") as send:
            if isinstance(reply, Exception):
                send.side_effect = reply
            else:
                send.return_value.__enter__.return_value.read.return_value = json.dumps(reply or {}).encode()
            runpy.run_path(str(BRIDGE), run_name="__main__")
            result = json.loads(stdout.getvalue())
            if not sends:
                send.assert_not_called()
                return result
            send.assert_called_once()
            request = send.call_args.args[0]
            self.assertEqual(request.get_method(), "POST")
            return request.full_url, json.loads(request.data), result, request.get_header("Authorization")

    def test_interactive_decisions(self):
        for decision, expected in (("allow", "auto_approve"), ("deny", "deny"),
                                   ("ask", "ask"), ("unknown", "ask")):
            with self.subTest(decision=decision):
                url, body, result, authorization = self.invoke(reply={"decision": decision})
                self.assertEqual(url, BASE + "/wait")
                self.assertIsNone(authorization)
                self.assertEqual(body["target"], "echo test")
                self.assertEqual(body["toolCallId"], "call-1")
                self.assertEqual(result, {"decision": expected})

    def test_deny_preserves_reason(self):
        reply = {"decision": "deny", "reason": "Synthetic operator denial"}
        self.assertEqual(self.invoke(reply=reply)[2], reply)

    def test_offline_fallback(self):
        self.assertEqual(self.invoke(reply=TimeoutError())[2], {"decision": "ask"})

    def test_passive_tracking(self):
        for tool, decision in (("run_command", "ask"), ("ask_question", "allow")):
            with self.subTest(tool=tool):
                url, _, result, _ = self.invoke(tool=tool, interactive=tool == "ask_question")
                self.assertEqual(url, BASE + "/start")
                self.assertEqual(result, {"decision": decision})

    def test_cleanup_scope(self):
        self.assertEqual(self.invoke("PostToolUse"), (BASE + "/end", {"toolCallId": "call-1"}, {}, None))
        self.assertEqual(self.invoke("Stop"), (BASE + "/end", {"conversationId": "conversation-1"}, {}, None))

    def test_optional_secret_and_file_precedence(self):
        self.assertEqual(
            self.invoke(overrides={"DASHBOARD_HOOK_SECRET": "hook-fixture"})[3],
            "Bearer hook-fixture",
        )
        with TemporaryDirectory() as directory:
            secret_file = Path(directory) / "hook-secret"
            secret_file.write_text("file-fixture\n", encoding="utf-8")
            self.assertEqual(
                self.invoke(overrides={
                    "DASHBOARD_HOOK_SECRET": "hook-fixture",
                    "AI_DASHBOARD_HOOK_SECRET_FILE": str(secret_file),
                })[3],
                "Bearer file-fixture",
            )
            secret_file.unlink()
            self.assertEqual(
                self.invoke(overrides={"AI_DASHBOARD_HOOK_SECRET_FILE": str(secret_file)}, sends=False),
                {"decision": "ask"},
            )

    def test_invalid_configuration_skips_http(self):
        for overrides in (
            {"DASHBOARD_HOOK_SECRET": ""},
            {"DASHBOARD_HOOK_SECRET": "fixture\r\nInjected: header"},
            {"AI_DASHBOARD_URL": "http://example.test:8080"},
            {"AI_DASHBOARD_URL": "http://127.0.0.1@example.test:8080"},
            {"AI_DASHBOARD_URL": "http://127.0.0.1:8080/other"},
            {"AI_DASHBOARD_URL": "http://127.0.0.1:8080?"},
        ):
            with self.subTest(overrides=overrides):
                self.assertEqual(self.invoke(overrides=overrides, sends=False), {"decision": "ask"})

    def test_authentication_failure_uses_terminal(self):
        reply = HTTPError(BASE + "/wait", 401, "Unauthorized", {}, None)
        self.assertEqual(self.invoke(reply=reply)[2], {"decision": "ask"})

    def test_network_policy_disables_proxy_and_redirects(self):
        with patch.dict("os.environ", {"http_proxy": "http://proxy.test:8080"}, clear=True), \
                patch("urllib.request.build_opener", wraps=build_opener) as factory:
            self.invoke()
            proxy, redirects = factory.call_args.args
            self.assertEqual(proxy.proxies, {})
            self.assertIsNone(redirects.redirect_request(None, None, 307, "", {}, "http://other.test"))
