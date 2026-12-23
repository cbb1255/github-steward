CREATE TABLE repositories (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    github_repo_id BIGINT NOT NULL UNIQUE,
    full_name VARCHAR(180) NOT NULL,
    default_branch VARCHAR(512) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL
);

CREATE TABLE analysis_runs (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    repository_id BIGINT NOT NULL,
    default_branch VARCHAR(512) NOT NULL,
    base_tag VARCHAR(512),
    base_sha VARCHAR(64),
    head_sha VARCHAR(64),
    status VARCHAR(24) NOT NULL,
    baseline_status VARCHAR(16) NOT NULL,
    compare_status VARCHAR(16),
    facts_json LONGTEXT,
    report_json LONGTEXT,
    error_code VARCHAR(64),
    error_message VARCHAR(400),
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_analysis_repository FOREIGN KEY (repository_id) REFERENCES repositories (id)
);

CREATE INDEX idx_analysis_repository_time ON analysis_runs (repository_id, created_at, id);

CREATE TABLE todos (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    run_id BIGINT NOT NULL,
    suggestion_id VARCHAR(32) NOT NULL,
    text VARCHAR(600) NOT NULL,
    created_at TIMESTAMP(6) NOT NULL,
    CONSTRAINT fk_todo_analysis FOREIGN KEY (run_id) REFERENCES analysis_runs (id),
    CONSTRAINT uk_todo_suggestion UNIQUE (run_id, suggestion_id)
);
