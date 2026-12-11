-- Rename overview_plan to blueprint, task.plan_id to task.blueprint_id, and team_assignment scope 'PLAN' to 'BLUEPRINT' (UTF-8)

PRAGMA foreign_keys = OFF;

-- 1. Rename overview_plan -> blueprint
CREATE TABLE blueprint (
    id TEXT PRIMARY KEY,
    project_id TEXT NOT NULL REFERENCES project(id) ON DELETE CASCADE,
    title TEXT NOT NULL,
    summary_markdown TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'ACTIVE', 'PAUSED', 'COMPLETED', 'ARCHIVED')),
    priority_levels INTEGER NOT NULL DEFAULT 3 CHECK (priority_levels >= 1 AND priority_levels <= 10),
    is_default INTEGER NOT NULL DEFAULT 0 CHECK (is_default IN (0, 1)),
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

INSERT INTO blueprint (
    id, project_id, title, summary_markdown, status, priority_levels, is_default, created_at, updated_at
)
SELECT
    id, project_id, title, summary_markdown, status, priority_levels, is_default, created_at, updated_at
FROM overview_plan;

DROP TABLE overview_plan;

CREATE INDEX IF NOT EXISTS idx_blueprint_project
    ON blueprint (project_id, created_at);

-- 2. Rebuild team_assignment with scope_type 'BLUEPRINT'
CREATE TABLE team_assignment_v3 (
    id TEXT PRIMARY KEY,
    scope_type TEXT NOT NULL CHECK (scope_type IN ('PROJECT', 'BLUEPRINT')),
    scope_id TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('ORCHESTRATOR', 'CODER', 'REVIEWER')),
    model_id TEXT NOT NULL REFERENCES model_catalog(id) ON DELETE RESTRICT,
    created_at TEXT NOT NULL,
    UNIQUE (scope_type, scope_id, role, model_id)
);

INSERT INTO team_assignment_v3 (id, scope_type, scope_id, role, model_id, created_at)
SELECT
    id,
    CASE WHEN scope_type = 'PLAN' THEN 'BLUEPRINT' ELSE scope_type END,
    scope_id,
    role,
    model_id,
    created_at
FROM team_assignment;

DROP TABLE team_assignment;
ALTER TABLE team_assignment_v3 RENAME TO team_assignment;

CREATE INDEX IF NOT EXISTS idx_team_assignment_scope
    ON team_assignment (scope_type, scope_id, role);

-- 3. Rebuild task with blueprint_id referencing blueprint(id)
CREATE TABLE task_v3 (
    id TEXT PRIMARY KEY,
    blueprint_id TEXT NOT NULL REFERENCES blueprint(id) ON DELETE CASCADE,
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
    evidence_json TEXT NOT NULL DEFAULT '{}',
    version INTEGER NOT NULL DEFAULT 1,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    completed_at TEXT
);

INSERT INTO task_v3 (
    id, blueprint_id, title, description, priority_rank, priority_label, status, blocked_reason,
    progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id,
    latest_note, evidence_json, version, created_at, updated_at, completed_at
)
SELECT
    id, plan_id, title, description, priority_rank, priority_label, status, blocked_reason,
    progress_percent, coder_agent, coder_model_id, reviewer_agent, reviewer_model_id,
    latest_note, evidence_json, version, created_at, updated_at, completed_at
FROM task;

DROP TABLE task;
ALTER TABLE task_v3 RENAME TO task;

CREATE INDEX IF NOT EXISTS idx_task_blueprint_priority
    ON task (blueprint_id, priority_rank, status, created_at);

PRAGMA foreign_keys = ON;
