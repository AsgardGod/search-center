CREATE TABLE search_document (
    id VARCHAR(64) NOT NULL,
    title VARCHAR(512) NOT NULL,
    content LONGTEXT NOT NULL,
    category VARCHAR(64) NULL,
    tags JSON NOT NULL,
    status VARCHAR(32) NOT NULL,
    attributes JSON NOT NULL,
    deleted TINYINT(1) NOT NULL DEFAULT 0,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_search_document_sync (updated_at, id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE sync_checkpoint (
    sync_name VARCHAR(64) NOT NULL,
    last_updated_at DATETIME(3) NULL,
    last_id VARCHAR(64) NULL,
    last_run_at DATETIME(3) NULL,
    last_status VARCHAR(16) NULL,
    last_error VARCHAR(1024) NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (sync_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

INSERT INTO sync_checkpoint (sync_name, last_updated_at, last_id, last_run_at, last_status, last_error, updated_at)
VALUES ('search_document', NULL, NULL, NULL, NULL, NULL, UTC_TIMESTAMP(3));

CREATE TABLE reindex_job (
    id VARCHAR(36) NOT NULL,
    status VARCHAR(16) NOT NULL,
    target_index VARCHAR(128) NULL,
    previous_index VARCHAR(128) NULL,
    total_docs BIGINT NULL,
    processed_docs BIGINT NOT NULL DEFAULT 0,
    failed_docs BIGINT NOT NULL DEFAULT 0,
    error_message VARCHAR(2048) NULL,
    created_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (id),
    KEY idx_reindex_job_status (status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE job_lock (
    lock_name VARCHAR(64) NOT NULL,
    owner VARCHAR(128) NOT NULL,
    locked_until DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    PRIMARY KEY (lock_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
