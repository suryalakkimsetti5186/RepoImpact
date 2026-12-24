-- RepoImpact Phase 4 schema. Written to run on MySQL 8 and, for tests, on H2 in MySQL mode.
-- Every statement is idempotent so it can run at each start-up.

CREATE TABLE IF NOT EXISTS analysis_run (
    id                BIGINT AUTO_INCREMENT PRIMARY KEY,
    delivery_id       VARCHAR(100)  NOT NULL,
    event_kind        VARCHAR(20)   NOT NULL,
    repository        VARCHAR(255)  NOT NULL,
    branch            VARCHAR(255)  NOT NULL,
    pr_number         INT           NULL,
    base_sha          VARCHAR(64)   NULL,
    compare_base_sha  VARCHAR(64)   NULL,
    head_sha          VARCHAR(64)   NOT NULL,
    status            VARCHAR(20)   NOT NULL,
    error_message     TEXT          NULL,
    changed_files     INT           NOT NULL DEFAULT 0,
    changed_methods   INT           NOT NULL DEFAULT 0,
    affected_methods  INT           NOT NULL DEFAULT 0,
    warnings          TEXT          NULL,
    created_at        DATETIME(6)   NOT NULL,
    started_at        DATETIME(6)   NULL,
    finished_at       DATETIME(6)   NULL,
    CONSTRAINT uq_analysis_run_delivery UNIQUE (delivery_id)
);

CREATE TABLE IF NOT EXISTS changed_method (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id       BIGINT        NOT NULL,
    method_id    TEXT          NOT NULL,
    class_name   VARCHAR(512)  NOT NULL,
    file         VARCHAR(1024) NOT NULL,
    change_type  VARCHAR(20)   NOT NULL,
    start_line   INT           NOT NULL,
    end_line     INT           NOT NULL,
    CONSTRAINT fk_changed_method_run FOREIGN KEY (run_id) REFERENCES analysis_run (id)
);

CREATE TABLE IF NOT EXISTS affected_method (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id        BIGINT        NOT NULL,
    method_id     TEXT          NOT NULL,
    class_name    VARCHAR(512)  NOT NULL,
    file          VARCHAR(1024) NOT NULL,
    relationship  VARCHAR(20)   NOT NULL,
    distance      INT           NOT NULL,
    confidence    VARCHAR(20)   NOT NULL,
    call_path     TEXT          NOT NULL,
    CONSTRAINT fk_affected_method_run FOREIGN KEY (run_id) REFERENCES analysis_run (id)
);

-- Phase 5: test impact analysis. One test_impact_run row per analysis; the other tables hold its results and
-- are replaced as a whole when the analysis is recomputed.
CREATE TABLE IF NOT EXISTS test_impact_run (
    analysis_id                 BIGINT        NOT NULL PRIMARY KEY,
    status                      VARCHAR(20)   NOT NULL,
    error_message               TEXT          NULL,
    head_sha                    VARCHAR(64)   NOT NULL,
    total_tests                 INT           NOT NULL DEFAULT 0,
    disabled_tests              INT           NOT NULL DEFAULT 0,
    changed_methods             INT           NOT NULL DEFAULT 0,
    affected_production_methods INT           NOT NULL DEFAULT 0,
    selected_tests              INT           NOT NULL DEFAULT 0,
    optional_tests              INT           NOT NULL DEFAULT 0,
    unmapped_tests              INT           NOT NULL DEFAULT 0,
    not_affected_tests          INT           NOT NULL DEFAULT 0,
    reduction_selective         DOUBLE        NOT NULL DEFAULT 0,
    reduction_conservative      DOUBLE        NOT NULL DEFAULT 0,
    analysis_millis             BIGINT        NOT NULL DEFAULT 0,
    confidence_counts           VARCHAR(255)  NULL,
    impact_type_counts          VARCHAR(255)  NULL,
    warnings                    TEXT          NULL,
    started_at                  DATETIME(6)   NULL,
    finished_at                 DATETIME(6)   NULL,
    CONSTRAINT fk_test_impact_run_analysis FOREIGN KEY (analysis_id) REFERENCES analysis_run (id)
);

CREATE TABLE IF NOT EXISTS test_methods (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    analysis_id      BIGINT        NOT NULL,
    test_id          TEXT          NOT NULL,
    class_name       VARCHAR(512)  NOT NULL,
    method_name      VARCHAR(255)  NOT NULL,
    declaring_class  VARCHAR(512)  NOT NULL,
    inherited_from   VARCHAR(512)  NULL,
    node_id          TEXT          NOT NULL,
    file_path        VARCHAR(1024) NOT NULL,
    package_name     VARCHAR(512)  NOT NULL,
    framework        VARCHAR(20)   NOT NULL,
    kind             VARCHAR(20)   NOT NULL,
    annotations      VARCHAR(512)  NOT NULL,
    disabled         BOOLEAN       NOT NULL DEFAULT FALSE,
    CONSTRAINT fk_test_methods_analysis FOREIGN KEY (analysis_id) REFERENCES analysis_run (id)
);

CREATE TABLE IF NOT EXISTS test_method_dependencies (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    test_method_id        BIGINT        NOT NULL,
    production_method_id  TEXT          NOT NULL,
    confidence            VARCHAR(20)   NOT NULL,
    strategy              VARCHAR(20)   NOT NULL,
    call_path             TEXT          NOT NULL,
    CONSTRAINT fk_test_method_dependencies_test FOREIGN KEY (test_method_id) REFERENCES test_methods (id)
);

CREATE TABLE IF NOT EXISTS test_impact_results (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    analysis_id     BIGINT        NOT NULL,
    test_method_id  BIGINT        NOT NULL,
    impact_type     VARCHAR(20)   NOT NULL,
    confidence      VARCHAR(10)   NOT NULL,
    reason          TEXT          NOT NULL,
    recommendation  VARCHAR(20)   NOT NULL,
    distance        INT           NOT NULL DEFAULT 0,
    call_path       TEXT          NOT NULL,
    CONSTRAINT fk_test_impact_results_analysis FOREIGN KEY (analysis_id) REFERENCES analysis_run (id),
    CONSTRAINT fk_test_impact_results_test FOREIGN KEY (test_method_id) REFERENCES test_methods (id)
);

-- Phase 7.2: test execution. One row per request to run the selected tests of an analysis. Reruns add rows;
-- earlier rows become SUPERSEDED. Results are replaced only through TestExecutionStore.finish.
CREATE TABLE IF NOT EXISTS test_execution_run (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    analysis_id        BIGINT        NOT NULL,
    repository         VARCHAR(255)  NOT NULL,
    pr_number          INT           NULL,
    head_sha           VARCHAR(64)   NOT NULL,
    status             VARCHAR(20)   NOT NULL,
    reason             VARCHAR(1000) NULL,
    build_tool         VARCHAR(20)   NULL,
    include_optional   BOOLEAN       NOT NULL DEFAULT FALSE,
    selected_test_ids  MEDIUMTEXT    NOT NULL,
    selected_count     INT           NOT NULL DEFAULT 0,
    executed_count     INT           NOT NULL DEFAULT 0,
    passed_count       INT           NOT NULL DEFAULT 0,
    failed_count       INT           NOT NULL DEFAULT 0,
    error_count        INT           NOT NULL DEFAULT 0,
    skipped_count      INT           NOT NULL DEFAULT 0,
    not_run_count      INT           NOT NULL DEFAULT 0,
    queued_at          DATETIME(6)   NOT NULL,
    started_at         DATETIME(6)   NULL,
    finished_at        DATETIME(6)   NULL,
    duration_ms        BIGINT        NULL,
    log_tail           MEDIUMTEXT    NULL,
    error_message      TEXT          NULL,
    CONSTRAINT fk_test_execution_run_analysis FOREIGN KEY (analysis_id) REFERENCES analysis_run (id)
);

CREATE TABLE IF NOT EXISTS test_execution_result (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id           BIGINT        NOT NULL,
    test_id          TEXT          NOT NULL,
    outcome          VARCHAR(10)   NOT NULL,
    duration_ms      BIGINT        NOT NULL DEFAULT 0,
    failure_type     VARCHAR(255)  NULL,
    failure_message  TEXT          NULL,
    failure_excerpt  TEXT          NULL,
    CONSTRAINT fk_test_execution_result_run FOREIGN KEY (run_id) REFERENCES test_execution_run (id)
);

-- Phase 7.3: one row per pull request that RepoImpact has commented on (or tried to), so the comment is edited, not repeated.
CREATE TABLE IF NOT EXISTS pr_comment_state (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    repository         VARCHAR(255)  NOT NULL,
    pr_number          INT           NOT NULL,
    github_comment_id  BIGINT        NULL,
    comment_url        VARCHAR(500)  NULL,
    body_hash          VARCHAR(64)   NULL,
    last_analysis_id   BIGINT        NOT NULL,
    head_sha           VARCHAR(40)   NOT NULL,
    status             VARCHAR(12)   NOT NULL,
    error_message      TEXT          NULL,
    attempts           INT           NOT NULL DEFAULT 0,
    created_at         DATETIME(6)   NOT NULL,
    updated_at         DATETIME(6)   NOT NULL,
    CONSTRAINT uq_pr_comment_state_pr UNIQUE (repository, pr_number)
);

-- Phase 7.4a: where the commits of a pull request delivery come from. Keyed by delivery id so it can be written before
-- the run exists. A new table (not new columns on analysis_run) so existing databases need no ALTER.
CREATE TABLE IF NOT EXISTS analysis_run_source (
    delivery_id         VARCHAR(100)  NOT NULL PRIMARY KEY,
    head_repository     VARCHAR(255)  NULL,
    head_repository_id  BIGINT        NULL,
    base_repository_id  BIGINT        NULL,
    created_at          DATETIME(6)   NOT NULL
);

-- Phase 7.5a: append-only history of status changes of analyses, test impact runs and test executions. New table, so
-- existing databases need no ALTER. Rows are written in the same transaction as the change they describe.
CREATE TABLE IF NOT EXISTS workflow_event (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    kind         VARCHAR(20)   NOT NULL,
    run_id       BIGINT        NOT NULL,
    analysis_id  BIGINT        NOT NULL,
    from_status  VARCHAR(20)   NULL,
    to_status    VARCHAR(20)   NOT NULL,
    reason       VARCHAR(1000) NULL,
    created_at   DATETIME(6)   NOT NULL,
    -- id is already unique, so these two constraints add no rule, they exist to give the two history queries an index
    -- using only the constraint syntax the rest of this file already uses on MySQL and on H2.
    CONSTRAINT uq_workflow_event_analysis UNIQUE (analysis_id, id),
    CONSTRAINT uq_workflow_event_run UNIQUE (kind, run_id, id)
);

-- Phase 7.5a: one row per logical event (repository + pull request or branch + head commit, hashed), so the same event
-- arriving under another delivery id cannot create a second analysis. The unique key makes that hold under concurrency
-- and across restarts. Runs created before this table existed have no row and keep working.
CREATE TABLE IF NOT EXISTS analysis_event_key (
    event_key   VARCHAR(64)  NOT NULL PRIMARY KEY,
    run_id      BIGINT       NOT NULL,
    created_at  DATETIME(6)  NOT NULL,
    CONSTRAINT fk_analysis_event_key_run FOREIGN KEY (run_id) REFERENCES analysis_run (id)
);
<<<<<<< HEAD

-- Phase 7.5b: one row per held lease. A lease is exclusive ownership of a run (ANALYSIS:<id>, TEST_IMPACT:<analysis id>,
-- EXECUTION:<id>) or of a pull request comment (COMMENT:<repository>#<number>). The primary key makes acquisition atomic.
-- Every time is taken from the database clock (CURRENT_TIMESTAMP), never from an application instance. New table, so
-- existing databases need no ALTER. A row whose expires_at has passed may be taken over by anyone.
CREATE TABLE IF NOT EXISTS run_lease (
    lease_key     VARCHAR(300) NOT NULL PRIMARY KEY,
    lease_owner   VARCHAR(120) NOT NULL,
    acquired_at   DATETIME(6)  NOT NULL,
    heartbeat_at  DATETIME(6)  NOT NULL,
    expires_at    DATETIME(6)  NOT NULL
);

-- Phase 7.5c: retry state, one row per (kind, run). New table only, so older databases upgrade by restarting.
-- State is SCHEDULED, DISPATCHED, SUCCEEDED, EXHAUSTED, NOT_RETRYABLE or CANCELLED. Times come from the database clock.
-- The reason holds only an exception class name and a fixed code, never a message.
CREATE TABLE IF NOT EXISTS workflow_retry (
    kind          VARCHAR(20)  NOT NULL,
    run_id        BIGINT       NOT NULL,
    state         VARCHAR(20)  NOT NULL,
    attempt       INT          NOT NULL,
    max_attempts  INT          NOT NULL,
    category      VARCHAR(20)  NOT NULL,
    reason        VARCHAR(200) NOT NULL,
    next_retry_at DATETIME(6)  NULL,
    created_at    DATETIME(6)  NOT NULL,
    updated_at    DATETIME(6)  NOT NULL,
    PRIMARY KEY (kind, run_id)
);
=======
>>>>>>> 2ff6c7873a65302058ac056040bf493c7cace768
