-- Enforce at most one default blueprint per project (UTF-8)

UPDATE blueprint
SET is_default = 0
WHERE is_default = 1
  AND id NOT IN (
      SELECT kept_id
      FROM (
          SELECT id AS kept_id,
                 ROW_NUMBER() OVER (
                     PARTITION BY project_id
                     ORDER BY CASE WHEN status = 'ARCHIVED' THEN 1 ELSE 0 END, created_at ASC, id ASC
                 ) AS rn
          FROM blueprint
          WHERE is_default = 1
      )
      WHERE rn = 1
  );

CREATE UNIQUE INDEX IF NOT EXISTS idx_blueprint_default_per_project
    ON blueprint (project_id)
    WHERE is_default = 1;
