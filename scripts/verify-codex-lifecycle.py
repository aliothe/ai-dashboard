#!/usr/bin/env python3
"""Verify the supervised dashboard workflow with Codex's native MCP client."""

import argparse
from contextlib import contextmanager, closing
import http.client
import json
import os
from pathlib import Path
import queue
import re
import shutil
import subprocess
import tempfile
import threading
import time
from uuid import uuid4

ORCHESTRATOR = {"agentId": "fixture-orchestrator", "modelId": "claude-opus-4"}
CODER = {"agentId": "fixture-coder", "modelId": "claude-sonnet-4"}
REVIEWER = {"agentId": "fixture-reviewer", "modelId": "gemini-2.5-pro"}
SERVER = "lifecycle-fixture"


def require(condition, message):
    if not condition:
        raise RuntimeError(message)


@contextmanager
def process(command, directory, environment, output, errors):
    with errors.open("a", encoding="utf-8") as stderr:
        child = subprocess.Popen(
            command, cwd=directory, env=environment, stdin=subprocess.PIPE,
            stdout=output, stderr=stderr, text=True, encoding="utf-8",
        )
        try:
            yield child
        finally:
            if child.poll() is None:
                child.terminate()
                try:
                    child.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    child.kill()
                    child.wait()
            child.stdin.close()
            if child.stdout is not None:
                child.stdout.close()


class CodexClient:
    def __init__(self, process_handle, workspace):
        self.process = process_handle
        self.responses = queue.Queue()
        threading.Thread(target=self.read_responses, daemon=True).start()
        self.rpc("initialize", {
            "clientInfo": {"name": SERVER, "version": "1.0"},
            "capabilities": {"experimentalApi": True},
        })
        self.send({"method": "initialized"})
        self.thread = self.rpc("thread/start", {
            "ephemeral": True, "cwd": str(workspace),
            "approvalPolicy": "on-request", "sandbox": "workspace-write",
        })["thread"]["id"]
        for _ in range(12):
            servers = self.rpc("mcpServerStatus/list", {"threadId": self.thread})["data"]
            for server in servers:
                if server["name"] == SERVER and server["tools"]:
                    print(f"Native discovery found {len(server['tools'])} tools")
                    return
            time.sleep(0.5)
        raise RuntimeError("The native client did not discover dashboard tools")

    def read_responses(self):
        try:
            for line in self.process.stdout:
                self.responses.put(json.loads(line))
        except (OSError, ValueError) as error:
            self.responses.put(error)
        finally:
            self.responses.put(EOFError("Codex closed its response stream"))

    def send(self, message):
        self.process.stdin.write(json.dumps(message) + "\n")
        self.process.stdin.flush()

    def rpc(self, method, params):
        request_id = str(uuid4())
        self.send({"id": request_id, "method": method, "params": params})
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            try:
                response = self.responses.get(timeout=max(0, deadline - time.monotonic()))
            except queue.Empty:
                break
            if isinstance(response, Exception):
                raise response
            if response.get("id") == request_id:
                require("error" not in response, f"{method} returned {response.get('error')}")
                return response["result"]
        raise TimeoutError(f"{method} exceeded the response deadline")

    def call(self, tool, rejected=False, **arguments):
        result = self.rpc("mcpServer/tool/call", {
            "server": SERVER, "threadId": self.thread, "tool": tool, "arguments": arguments,
        })
        require(bool(result.get("isError")) == rejected,
                f"{tool} returned an unexpected result: {result}")
        if rejected:
            return None
        values = [json.loads(item["text"]) for item in result["content"]]
        return values[0] if len(values) == 1 else values


def operator(port, method, path, body=None):
    with closing(http.client.HTTPConnection("127.0.0.1", port, timeout=5)) as connection:
        connection.request(method, "/ui/api/" + path,
                           body=json.dumps(body) if body is not None else None,
                           headers={"X-Dashboard-Request": "1", "Content-Type": "application/json"})
        response = connection.getresponse()
        payload = response.read()
        require(response.status in (200, 201, 204), f"{method} {path}: {response.status} {payload}")
        return json.loads(payload) if payload else None


def create_fixture(client, name):
    return client.call("create_project", name=name,
                       orchestratorModelId=ORCHESTRATOR["modelId"],
                       coderModelIds=[CODER["modelId"]], reviewerModelIds=[REVIEWER["modelId"]])


def create_task(client, blueprint, title, priority="P0"):
    return client.call("create_task", blueprintId=blueprint, title=title,
                       priority=priority, **ORCHESTRATOR)["task"]["id"]


def start_task(client, task_id):
    claim_id = client.call("start_task", taskId=task_id, **CODER)["claimId"]
    require(bool(claim_id), "Coding start omitted its claim ID")
    return {"taskId": task_id, "claimId": claim_id, **CODER}


def review_task(client, blueprint, task_id):
    result = client.call("claim_next_task", blueprintId=blueprint, role="REVIEWER", **REVIEWER)
    require(result["claimed"] and result["task"]["id"] == task_id, "Claimed the wrong review task")
    return {"taskId": task_id, "claimId": result["claimId"], **REVIEWER}


def task_state(client, blueprint, task_id):
    snapshot = client.call("get_blueprint", blueprintId=blueprint)
    return next(task for tier in snapshot["tiers"] for task in tier["tasks"] if task["id"] == task_id)


def first_session(client, port):
    fixture = create_fixture(client, "Disposable primary project")
    primary = fixture["defaultBlueprint"]["id"]
    sibling = client.call("create_blueprint", projectId=fixture["project"]["id"],
                          title="Disposable sibling blueprint")["id"]
    separate = create_fixture(client, "Disposable independent project")["defaultBlueprint"]["id"]
    first = create_task(client, primary, "Initial P0 review cycle")
    lower = create_task(client, primary, "P1 work pending approval", "P1")
    sibling_task = create_task(client, sibling, "Independent sibling P1", "P1")
    separate_task = create_task(client, separate, "Independent project P1", "P1")
    client.call("start_task", rejected=True, taskId=first, **CODER)
    operator(port, "POST", f"blueprints/{primary}/approve")
    operator(port, "POST", f"blueprints/{sibling}/approve")
    operator(port, "POST", f"blueprints/{separate}/approve")
    sibling_claim = start_task(client, sibling_task)
    separate_claim = start_task(client, separate_task)
    initial = start_task(client, first)
    client.call("submit_for_review", **initial)
    client.call("claim_next_task", rejected=True, blueprintId=primary, role="REVIEWER",
                agentId=CODER["agentId"], modelId=REVIEWER["modelId"])
    client.call("request_changes", feedbackNote="Synthetic reviewer requested a revision",
                **review_task(client, primary, first))
    client.call("start_task", rejected=True, taskId=lower, **CODER)
    revision = start_task(client, first)
    require(initial["claimId"] != revision["claimId"], "Revision reused the old claim")
    client.call("report_task_progress", rejected=True, progressPercent=20, note="Late result", **initial)
    client.call("submit_for_review", **revision)
    client.call("approve_task", **review_task(client, primary, first))
    require(task_state(client, primary, first)["status"] == "DONE", "P0 task did not complete")
    print("Draft gate, distinct reviewer, requested changes, resubmission and priority unlock passed")

    lower_claim = start_task(client, lower)
    urgent = create_task(client, primary, "Urgent P0 task")
    require(task_state(client, primary, lower)["blockedReason"] == "PREEMPTED_BY_HIGHER_PRIORITY",
            "New P0 task did not preempt the P1 task")
    for blueprint, task_id, claim in ((sibling, sibling_task, sibling_claim),
                                      (separate, separate_task, separate_claim)):
        require(task_state(client, blueprint, task_id)["status"] == "IN_PROGRESS",
                "Unrelated task was preempted")
        client.call("report_task_progress", progressPercent=30, note="Independent task running", **claim)
    client.call("report_task_progress", rejected=True, progressPercent=30, note="Preempted", **lower_claim)
    urgent_claim = start_task(client, urgent)
    waiting = client.call("request_user_input", role="CODER", question="Choose fixture option A or B.",
                          **urgent_claim)
    require(waiting["blockedReason"] == "AWAITING_USER_INPUT", "Human input did not halt the task")
    operator(port, "PATCH", f"tasks/{urgent}/action",
             {"action": "UNBLOCK_MANUAL", "note": "Synthetic operator selected option A"})
    events = operator(port, "GET", f"tasks/{urgent}/events")
    require(any("option A" in event.get("message", "") for event in events), "Operator answer is missing")
    recovered = start_task(client, urgent)
    require(urgent_claim["claimId"] != recovered["claimId"], "Human recovery reused the old claim")
    print("Urgent preemption, blueprint and project isolation, and human input recovery passed")
    return primary, lower, recovered


def second_session(client, primary, lower, recovered):
    client.call("report_task_progress", progressPercent=70, note="Resumed after client restart",
                **recovered)
    client.call("submit_for_review", **recovered)
    client.call("approve_task", **review_task(client, primary, recovered["taskId"]))
    require(task_state(client, primary, lower)["status"] == "TODO", "Approval did not unblock P1")
    replacement = start_task(client, lower)
    client.call("submit_for_review", **replacement)
    client.call("approve_task", **review_task(client, primary, lower))
    require(task_state(client, primary, lower)["status"] == "DONE", "Resumed P1 task did not complete")
    print("Client interruption, persistent claim recovery, review and resumed P1 work passed")


def resolve_java():
    java_home = os.environ.get("JAVA_HOME")
    if java_home:
        candidate = Path(java_home) / "bin" / "java"
        if candidate.is_file() and os.access(candidate, os.X_OK):
            return str(candidate)
    return shutil.which("java") or "java"


def wait_for_port(server, log_file, err_file, database):
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline and server.poll() is None:
        log = log_file.read_text(encoding="utf-8")
        match = re.search(r"Listening on: http://127\.0\.0\.1:(\d+)", log)
        if match:
            port = int(match[1])
            require(port not in (0, 8080) and str(database) in log,
                    "Server did not confirm the disposable database and port")
            return port
        time.sleep(0.15)
    stdout_tail = log_file.read_text(encoding="utf-8")[-2000:] if log_file.exists() else ""
    stderr_tail = err_file.read_text(encoding="utf-8")[-2000:] if err_file.exists() else ""
    raise RuntimeError(f"Disposable dashboard failed to start: {stdout_tail}\n{stderr_tail}".strip())


def run(codex, jar, directory, scenario=None):
    database = directory / "fixture.db"
    codex_config = directory / "codex"
    codex_config.mkdir()
    environment = {
        "HOME": str(directory), "CODEX_HOME": str(codex_config), "PATH": "/usr/bin:/bin",
        "LANG": "C.UTF-8", "QUARKUS_DATASOURCE_JDBC_URL":
            f"jdbc:sqlite:{database}?transaction_mode=IMMEDIATE&foreign_keys=on&busy_timeout=5000&journal_mode=WAL",
        "QUARKUS_FLYWAY_REPAIR_AT_START": "false", "QUARKUS_HTTP_PORT": "0",
        "QUARKUS_HTTP_HOST": "127.0.0.1", "DASHBOARD_DEV_SEED_ENABLED": "false",
    }
    log_file = directory / "dashboard.log"
    err_file = directory / "dashboard.err"
    cli_command = [str(codex), "app-server", "--listen", "stdio://"]
    java_command = [resolve_java(), "--enable-native-access=ALL-UNNAMED", "-jar", str(jar)]
    with log_file.open("w", encoding="utf-8") as log, process(
        java_command, directory, environment, log, err_file,
    ) as server:
        port = wait_for_port(server, log_file, err_file, database)
        config = codex_config / "config.toml"
        config.write_text(f'[mcp_servers.{SERVER}]\nurl = "http://127.0.0.1:{port}/mcp"\n',
                          encoding="utf-8")
        config.chmod(0o400)
        if scenario is not None:
            @contextmanager
            def connect():
                with process(cli_command, directory, environment, subprocess.PIPE,
                             directory / "codex.err") as cli:
                    yield CodexClient(cli, directory)
            scenario(connect)
            return
        with process(cli_command, directory, environment, subprocess.PIPE, directory / "codex.err") as cli:
            primary, lower, recovered = first_session(CodexClient(cli, directory), port)
        with process(cli_command, directory, environment, subprocess.PIPE, directory / "codex.err") as cli:
            second_session(CodexClient(cli, directory), primary, lower, recovered)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--codex", required=True, type=Path, help="Path to the native Codex executable")
    parser.add_argument("--jar", required=True, type=Path, help="Path to the packaged dashboard JAR")
    args = parser.parse_args()
    codex = args.codex.resolve(strict=True)
    jar = args.jar.resolve(strict=True)
    print(subprocess.check_output([str(codex), "--version"], text=True).strip())
    with tempfile.TemporaryDirectory(prefix="dashboard-codex-lifecycle-") as directory:
        run(codex, jar, Path(directory))
    print("Native Codex MCP lifecycle passed on a disposable database.")


if __name__ == "__main__":
    main()
