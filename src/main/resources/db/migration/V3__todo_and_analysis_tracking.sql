ALTER TABLE analysis_runs ADD COLUMN target_tag VARCHAR(512);
ALTER TABLE analysis_runs ADD COLUMN model_config VARCHAR(512);
CREATE INDEX idx_analysis_repository_head ON analysis_runs (repository_id, head_sha, created_at, id);

ALTER TABLE todos ADD COLUMN status VARCHAR(16) NOT NULL DEFAULT 'OPEN';
ALTER TABLE todos ADD COLUMN issue_number BIGINT;
ALTER TABLE todos ADD COLUMN issue_state VARCHAR(20);
