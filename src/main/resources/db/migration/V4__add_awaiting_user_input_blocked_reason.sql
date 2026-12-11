-- Allow AWAITING_USER_INPUT blocked_reason on task rows so agents can explicitly flag tasks waiting for human input (UTF-8)

PRAGMA foreign_keys = OFF;

CREATE TABLE task_v4 (
    id TEXT PRIMARY KEY,
    blueprint_id TEXT NOT NULL REFERENCES blueprint(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    priority_rank INTEGER NOT NULL CHECK (priority_rank >= 0),
    priority_label TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE', 'CANCELLED')),
    blocked_reason TEXT NOT NULL DEFAULT 'NONE' CHECK (blocked_reason IN ('NONE', 'PREEMPTED_BY_HIGHER_PRIORITY', 'MANUAL', 'AWAITING_USER_INPUT')),
    progress_percent INTEGER NOT NULL DEFAULT 0 CHECK (progress_percent >= 0 AND progress_percent <= 100),
    coder_agent TEXT,
    coder_model_id TEXT REFERENCES model_catalog(id) ON DELETE SET NULL,
    reviewer_agent TEXT,
    reviewer_model_id TEXT REFERENCES model_catalog(id) ON DELETE SET NULL,
    latest_note TEXT NOT NULL DEFAULT '',
    evidence_json TEXT NOT NULL DEFAULT '{}',
    version INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    completed_at TEXT
);

INSERT INTO task_v4 (
    id, blueprint_id, title, description, priority_rank, priority_label, status, blocked_reason,
    progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id,
    latest_note, evidence_json, version, created_at, updated_at, completed_at
)
SELECT
    id, blueprint_id, title, description, priority_rank, priority_label, status, blocked_reason,
    progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id,
    latest_note, evidence_json, version, created_at, updated_at, completed_at
FROM task;

DROP TABLE task;
ALTER TABLE task_v4 RENAME TO task;

CREATE INDEX IF NOT EXISTS idx_task_blueprint_priority
    ON task (blueprint_id, priority_rank, status, created_at);

PRAGMA foreign_keys = ON;
