-- AI agent progress dashboard initial SQLite schema (UTF-8)

CREATE TABLE IF NOT EXISTS model_catalog (
    id TEXT PRIMARY KEY,
    display_name TEXT NOT NULL,
    provider TEXT NOT NULL,
    enabled INTEGER NOT NULL DEFAULT 1 CHECK (enabled IN (0, 1)),
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS project (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS overview_plan (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    summary_markdown TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'COMPLETED', 'ARCHIVED')),
    priority_levels INTEGER NOT NULL DEFAULT 3 CHECK (priority_levels >= 1 AND priority_levels <= 10),
    is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS team_assignment (
    id TEXT PRIMARY KEY,
    scope_type TEXT NOT NULL CHECK (scope_type IN ('PROJECT', 'PLAN')),
    scope_id TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('ORCHESTRATOR', 'CODER', 'REVIEWER')),
    model_id TEXT NOT NULL REFERENCES model_catalog(id) ON DELETE RESTRICT,
    created_at TEXT NOT NULL,
    UNIQUE (scope_type, scope_id, role, model_id)
);

CREATE TABLE IF NOT EXISTS task (
    id TEXT PRIMARY KEY,
    plan_id TEXT NOT NULL REFERENCES overview_plan(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    priority_rank INTEGER NOT NULL CHECK (priority_rank >= 0),
    priority_label TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('TODO', 'IN_PROGRESS', 'IN_REVIEW', 'BLOCKED', 'DONE', 'CANCELLED')),
    blocked_reason TEXT NOT NULL DEFAULT 'NONE' CHECK (blocked_reason IN ('NONE', 'PREEMPTED_BY_HIGHER_PRIORITY', 'MANUAL')),
    progress_percent INTEGER NOT NULL DEFAULT 0 CHECK (progress_percent >= 0 AND progress_percent <= 100),
    coder_agent TEXT,
    coder_model_id TEXT REFERENCES model_catalog(id) ON DELETE SET NULL,
    reviewer_agent TEXT,
    reviewer_model_id TEXT REFERENCES model_catalog(id) ON DELETE SET NULL,
    latest_note TEXT NOT NULL DEFAULT '',
    version INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    completed_at TEXT
);

CREATE TABLE IF NOT EXISTS task_event (
    id TEXT PRIMARY KEY,
    task_id TEXT NOT NULL REFERENCES task(id) ON DELETE CASCADE,
    agent_id TEXT NOT NULL,
    agent_role TEXT NOT NULL,
    model_id TEXT,
    event_type TEXT NOT NULL,
    message TEXT NOT NULL,
    progress_percent INTEGER CHECK (progress_percent IS NULL OR (progress_percent >= 0 AND progress_percent <= 100)),
    metadata_json TEXT NOT NULL DEFAULT '{}',
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_overview_plan_project
    ON overview_plan (project_id, created_at);

CREATE INDEX IF NOT EXISTS idx_team_assignment_scope
    ON team_assignment (scope_type, scope_id, role);

CREATE INDEX IF NOT EXISTS idx_task_plan_priority
    ON task (plan_id, priority_rank, status, created_at);

CREATE INDEX IF NOT EXISTS idx_task_event_task
    ON task_event (task_id, created_at);

-- Default model catalog entries (you can add, edit, or disable entries in the UI)
INSERT OR IGNORE INTO model_catalog (id, display_name, provider, enabled, created_at) VALUES
    ('claude-opus-4', 'Claude Opus 4', 'Anthropic', 1, '2026-01-01T00:00:00Z'),
    ('claude-sonnet-4', 'Claude Sonnet 4', 'Anthropic', 1, '2026-01-01T00:00:00Z'),
    ('gemini-2.5-pro', 'Gemini 2.5 Pro', 'Google', 1, '2026-01-01T00:00:00Z'),
    ('gemini-2.5-flash', 'Gemini 2.5 Flash', 'Google', 1, '2026-01-01T00:00:00Z'),
    ('gpt-5', 'GPT-5', 'OpenAI', 1, '2026-01-01T00:00:00Z'),
    ('qwen2.5-coder-32b', 'Qwen 2.5 Coder 32B (Local)', 'Ollama', 1, '2026-01-01T00:00:00Z');
