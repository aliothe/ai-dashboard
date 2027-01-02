ALTER TABLE model_catalog ADD COLUMN harness_name TEXT;
ALTER TABLE model_catalog ADD COLUMN source_id TEXT;
ALTER TABLE model_catalog ADD COLUMN native_id TEXT;

UPDATE model_catalog SET native_id = id;

-- Older syncs could write the harness name itself as the provider. Keep vendor-only rows unscoped.
UPDATE model_catalog
SET harness_name = lower(trim(provider)), source_id = lower(trim(provider))
WHERE lower(trim(provider)) IN ('antigravity', 'codex');

CREATE UNIQUE INDEX model_catalog_source_native
    ON model_catalog(harness_name, source_id, native_id)
    WHERE harness_name IS NOT NULL;
