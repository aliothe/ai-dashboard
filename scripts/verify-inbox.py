#!/usr/bin/env python3
"""Verify durable MCP inbox delivery with independent native Codex clients."""

import argparse
from pathlib import Path
import runpy
import tempfile

fixture = runpy.run_path(str(Path(__file__).with_name("verify-codex-lifecycle.py")))
require = fixture["require"]
SENDER = {"address": "codex-sender", "sessionLabel": "sender-1"}
RECEIVER = {"address": "codex-receiver", "sessionLabel": "receiver-2"}


def scenario(connect):
    with connect() as recipient:
        destination = fixture["create_fixture"](recipient, "Destination project")
        recipient.call("agent_heartbeat", address=RECEIVER["address"],
                       sessionLabel="receiver-1", disconnected=True)
    with connect() as sender:
        source = fixture["create_fixture"](sender, "Source project")
        blueprint = source["defaultBlueprint"]["id"]
        task = fixture["create_task"](sender, blueprint, "Inbox source task")
        destination_blueprint = destination["defaultBlueprint"]["id"]
        destination_task = fixture["create_task"](sender, destination_blueprint, "Inbox destination task")
        scope = {"projectId": source["project"]["id"], "blueprintId": blueprint, "taskId": task}
        request_args = dict(recipient=RECEIVER["address"], subject="Cross-project request",
                            body="Please check the fixture.", requestId="request-1", **scope)
        before = snapshots(sender, blueprint, task, destination_blueprint, destination_task)
        request = sender.call("send_message", **SENDER, **request_args)
        require(all(request[key] == value for key, value in scope.items()), "Request links are missing")
        require(request["sender"]["provenance"] == "LOCAL_UNVERIFIED", "Unexpected sender provenance")
    with connect() as sender, connect() as recipient:
        retry = sender.call("send_message", **(SENDER | {"sessionLabel": "sender-2"}), **request_args)
        require(retry["id"] == request["id"], "Retry created another message")
        inbox = recipient.call("list_messages", **RECEIVER)["messages"]
        require([entry["id"] for entry in inbox] == [request["id"]], "Delivery or deduplication failed")
        require(not inbox[0]["acknowledgedBy"], "Reading acknowledged the message")
        receipt = recipient.call("acknowledge_message", messageId=request["id"], **RECEIVER)
        require(receipt["acknowledgedBy"] == [RECEIVER["address"]], "Receipt was not recorded")
        reply = recipient.call("reply_message", messageId=request["id"], requestId="reply-1",
                               body="Fixture checked.", **RECEIVER)
        require(reply["parentId"] == request["id"] and reply["threadId"] == request["threadId"],
                "Reply does not link to the request thread")
        require(all(reply[key] == value for key, value in scope.items()), "Reply lost its scope")
        require(sender.call("list_messages", **SENDER)["messages"] == [reply], "Reply delivery failed")
        sent = sender.call("list_messages", folder="sent", **SENDER)["messages"]
        require([message["id"] for message in sent] == [request["id"]], "Sent list contains a duplicate")
        require(snapshots(sender, blueprint, task, destination_blueprint, destination_task) == before,
                "Inbox actions changed task state or history")


def snapshots(client, blueprint, task, destination_blueprint, destination_task):
    return [(fixture["task_state"](client, scope, task_id),
             client.call("get_task_events", taskId=task_id))
            for scope, task_id in ((blueprint, task), (destination_blueprint, destination_task))]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--codex", required=True, type=Path)
    parser.add_argument("--jar", required=True, type=Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory(prefix="dashboard-inbox-") as directory:
        fixture["run"](args.codex.resolve(strict=True), args.jar.resolve(strict=True),
                       Path(directory), scenario)
    print("Disconnected delivery, retry after restart, receipt, linked reply, and unchanged workflow passed.")
    print("Two independent native Codex clients used disposable SQLite. Antigravity was outside this run.")


if __name__ == "__main__":
    main()
