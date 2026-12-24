-- ============================================================================
-- M1 App Studio migration (PostgreSQL, idempotent)
-- Applies incremental changes for t_chat_room / t_chat_message / t_agent and
-- creates the application run / event / version / preview tables.
-- Safe to run repeatedly (also executed automatically at backend startup).
-- ============================================================================

-- ---------------------------------------------------------------------------
-- Existing table increments
-- ---------------------------------------------------------------------------
ALTER TABLE t_chat_room ADD COLUMN IF NOT EXISTS room_type varchar(16) NOT NULL DEFAULT 'CHAT';
ALTER TABLE t_chat_room ADD COLUMN IF NOT EXISTS app_template varchar(64);
ALTER TABLE t_chat_room ADD COLUMN IF NOT EXISTS active_version_id varchar(64);
CREATE INDEX IF NOT EXISTS idx_room_owner_type ON t_chat_room (owner_id, room_type, deleted);

ALTER TABLE t_chat_message ADD COLUMN IF NOT EXISTS run_id varchar(64);
CREATE INDEX IF NOT EXISTS idx_msg_run ON t_chat_message (run_id);

ALTER TABLE t_agent ADD COLUMN IF NOT EXISTS agent_type varchar(32) NOT NULL DEFAULT 'CUSTOM';
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_builder ON t_agent (user_id)
    WHERE agent_type = 'APP_BUILDER' AND deleted = 0;

-- ---------------------------------------------------------------------------
-- t_app_run: application run state machine + verification/error snapshot
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_run
(
    id                varchar(64)  NOT NULL,
    room_id           varchar(64)  NOT NULL,
    user_id           varchar(64)  NOT NULL,
    agent_id          varchar(64)  DEFAULT NULL,
    prompt            text         NOT NULL,
    client_request_id varchar(64)  DEFAULT NULL,
    status            varchar(24)  NOT NULL,
    phase             varchar(32)  DEFAULT NULL,
    base_version_id   varchar(64)  DEFAULT NULL,
    result_version_id varchar(64)  DEFAULT NULL,
    model_config_id   varchar(128) DEFAULT NULL,
    model_name        varchar(128) DEFAULT NULL,
    error_code        varchar(64)  DEFAULT NULL,
    error_message     text         DEFAULT NULL,
    verification      jsonb        DEFAULT NULL,
    token_usage       jsonb        DEFAULT NULL,
    create_time       timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    start_time        timestamp    DEFAULT NULL,
    end_time          timestamp    DEFAULT NULL,
    updated_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_app_run_room_time ON t_app_run (room_id, create_time DESC);
CREATE INDEX IF NOT EXISTS idx_app_run_status ON t_app_run (status);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_run_active ON t_app_run (room_id)
    WHERE status IN ('QUEUED', 'PREPARING', 'RUNNING', 'VERIFYING', 'SAVING');
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_run_client_request ON t_app_run (room_id, client_request_id)
    WHERE client_request_id IS NOT NULL;

-- ---------------------------------------------------------------------------
-- t_app_run_event: append-only run event log for SSE replay
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_run_event
(
    id          bigserial    NOT NULL,
    run_id      varchar(64)  NOT NULL,
    seq         integer      NOT NULL,
    app_id      varchar(64)  NOT NULL,
    type        varchar(32)  NOT NULL,
    agent_id    varchar(64)  DEFAULT NULL,
    agent_name  varchar(128) DEFAULT NULL,
    payload     jsonb        DEFAULT NULL,
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_run_event_seq ON t_app_run_event (run_id, seq);
CREATE INDEX IF NOT EXISTS idx_app_run_event_run ON t_app_run_event (run_id, seq);

-- ---------------------------------------------------------------------------
-- t_app_version: immutable source snapshots
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_version
(
    id                varchar(64)   NOT NULL,
    room_id           varchar(64)   NOT NULL,
    version_no        integer       NOT NULL,
    parent_version_id varchar(64)   DEFAULT NULL,
    run_id            varchar(64)   DEFAULT NULL,
    summary           varchar(512)  DEFAULT NULL,
    snapshot_path     varchar(1024) NOT NULL,
    tree_hash         varchar(128)  NOT NULL,
    file_count        integer       NOT NULL DEFAULT 0,
    size_bytes        bigint        NOT NULL DEFAULT 0,
    create_time       timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_version_no ON t_app_version (room_id, version_no);
CREATE INDEX IF NOT EXISTS idx_app_version_room ON t_app_version (room_id, version_no);

-- ---------------------------------------------------------------------------
-- t_app_preview: per-app runtime preview state (stable host port)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_preview
(
    room_id          varchar(64)  NOT NULL,
    provider         varchar(32)  NOT NULL DEFAULT 'docker',
    container_id     varchar(128) DEFAULT NULL,
    container_name   varchar(128) DEFAULT NULL,
    host_port        integer      DEFAULT NULL,
    preview_url      varchar(512) DEFAULT NULL,
    status           varchar(24)  NOT NULL DEFAULT 'STOPPED',
    last_error       text         DEFAULT NULL,
    dependency_hash  varchar(128) DEFAULT NULL,
    last_active_time timestamp    DEFAULT NULL,
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (room_id)
);

-- ---------------------------------------------------------------------------
-- updated_time triggers for new tables
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_update_time()
    RETURNS trigger AS
$$
BEGIN
    NEW.update_time = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_t_app_run_updated_time ON t_app_run;
CREATE OR REPLACE FUNCTION set_updated_time()
    RETURNS trigger AS
$$
BEGIN
    NEW.updated_time = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_t_app_run_updated_time ON t_app_run;
CREATE TRIGGER trg_t_app_run_updated_time
    BEFORE UPDATE ON t_app_run
    FOR EACH ROW EXECUTE FUNCTION set_updated_time();

DROP TRIGGER IF EXISTS trg_t_app_preview_update_time ON t_app_preview;
CREATE TRIGGER trg_t_app_preview_update_time
    BEFORE UPDATE ON t_app_preview
    FOR EACH ROW EXECUTE FUNCTION set_update_time();
