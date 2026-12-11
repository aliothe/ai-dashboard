-- Expand overview_plan.status to support DRAFT and PAUSED lifecycle states, and add task.evidence_json (UTF-8)

PRAGMA foreign_keys = OFF;

CREATE TABLE overview_plan_v2 (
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

INSERT INTO overview_plan_v2 (
    id, project_id, title, summary_markdown, status, priority_levels, is_default, created_at, updated_at
)
SELECT
    id, project_id, title, summary_markdown, status, priority_levels, is_default, created_at, updated_at
FROM overview_plan;

DROP TABLE overview_plan;

ALTER TABLE overview_plan_v2 RENAME TO overview_plan;

CREATE INDEX IF NOT EXISTS idx_overview_plan_project
    ON overview_plan (project_id, created_at);

ALTER TABLE task ADD COLUMN evidence_json TEXT NOT NULL DEFAULT '{}';

PRAGMA foreign_keys = ON;
