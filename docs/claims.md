# Task claims

When you claim work with `claim_next_task` or start coding with `start_task`, save the returned top-level `claimId` alongside the task ID. A successful claim creates a new UUID. Keep it with the agent and model that acquired the claim so you can continue the same assignment across a dashboard restart.

Send that `claimId` when you call `report_task_progress`, `submit_for_review`, `approve_task`, or `request_changes`. If you act as a coder or reviewer, include it in `block_task` and `request_user_input` as well. After a release or preemption, acquire the task again and use the new claim ID, even if you reuse the same agent and model.

## Recover assignments after upgrading from V5

V6 adds a claim ID column. Existing coder and reviewer assignments retain their status and owner fields and have an empty claim ID until you release and reacquire them.

1. In the dashboard, open the assigned task and select **Release claim**. The operator API also supports `POST /ui/api/tasks/{taskId}/release`.
2. If the task returns to **To do**, claim it as a coder using `claim_next_task` or `start_task`. If it remains **In review**, claim it as a reviewer using `claim_next_task`.
3. Save the new `claimId` and include it in subsequent worker calls.
