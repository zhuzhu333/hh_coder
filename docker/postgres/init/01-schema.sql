-- hh_coder PostgreSQL schema (migrated from MySQL)

-- ---------------------------------------------------------------------------
-- update_time 自动更新（等价于 MySQL 的 ON UPDATE CURRENT_TIMESTAMP）
-- ---------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION set_update_time()
    RETURNS trigger AS
$$
BEGIN
    NEW.update_time = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- ---------------------------------------------------------------------------
-- 用户
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_user
(
    id          varchar(64)  NOT NULL,
    username    varchar(64)  NOT NULL,
    password    varchar(128) NOT NULL,
    avatar      varchar(512) DEFAULT NULL,
    role        varchar(32)  NOT NULL DEFAULT 'user',
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_t_user_username_deleted ON t_user (username, deleted);
CREATE INDEX IF NOT EXISTS idx_t_user_update_time ON t_user (update_time);

-- ---------------------------------------------------------------------------
-- 模型配置
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_model_config
(
    id           varchar(64)  NOT NULL,
    user_id      varchar(64)  NOT NULL,
    name         varchar(64)  NOT NULL,
    provider     varchar(32)  NOT NULL DEFAULT 'openai',
    api_key      varchar(512) NOT NULL,
    endpoint_url varchar(512) NOT NULL,
    model_name   varchar(128) DEFAULT NULL,
    enabled      smallint     NOT NULL DEFAULT 0,
    supports_vision smallint  NOT NULL DEFAULT 0,
    create_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time  timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_t_model_config_user_deleted ON t_model_config (user_id, deleted);
CREATE INDEX IF NOT EXISTS idx_t_model_config_user_name_deleted ON t_model_config (user_id, name, deleted);
CREATE INDEX IF NOT EXISTS idx_t_model_config_update_time ON t_model_config (update_time);

-- ---------------------------------------------------------------------------
-- Agent
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_agent
(
    id              varchar(64)  NOT NULL,
    user_id         varchar(64)  NOT NULL,
    name            varchar(64)  NOT NULL,
    description     varchar(512) DEFAULT NULL,
    avatar_url      varchar(512) DEFAULT NULL,
    sys_prompt      text         DEFAULT NULL,
    model_config_id varchar(64)  NOT NULL,
    skill_path      varchar(512) DEFAULT NULL,
    mcp_config      jsonb        DEFAULT NULL,
    agent_type      varchar(32)  NOT NULL DEFAULT 'CUSTOM',
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_agent_user_deleted ON t_agent (user_id, deleted);
CREATE INDEX IF NOT EXISTS idx_agent_model_config ON t_agent (model_config_id);
CREATE UNIQUE INDEX IF NOT EXISTS uk_agent_builder ON t_agent (user_id)
    WHERE agent_type = 'APP_BUILDER' AND deleted = 0;

-- ---------------------------------------------------------------------------
-- 聊天室 / 聊天消息
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_chat_room
(
    id          varchar(64)  NOT NULL,
    owner_id    varchar(64)  NOT NULL,
    title       varchar(128) NOT NULL,
    agent_ids   jsonb        DEFAULT NULL,
    room_type   varchar(16)  NOT NULL DEFAULT 'CHAT',
    app_template varchar(64) DEFAULT NULL,
    app_template_name varchar(128) DEFAULT NULL,
    active_version_id varchar(64) DEFAULT NULL,
    current_conversation_id varchar(64) DEFAULT NULL,
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_room_owner ON t_chat_room (owner_id, deleted);
CREATE INDEX IF NOT EXISTS idx_room_update_time ON t_chat_room (update_time);
CREATE INDEX IF NOT EXISTS idx_room_owner_type ON t_chat_room (owner_id, room_type, deleted);

CREATE TABLE IF NOT EXISTS t_chat_message
(
    id          varchar(64) NOT NULL,
    room_id     varchar(64) NOT NULL,
    sender_type varchar(16) NOT NULL,
    sender_id   varchar(64) NOT NULL,
    content     text        DEFAULT NULL,
    tool_events jsonb       DEFAULT NULL,
    run_id      varchar(64) DEFAULT NULL,
    conversation_id varchar(64) DEFAULT NULL,
    capabilities jsonb      DEFAULT NULL,
    attachments jsonb       DEFAULT NULL,
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_msg_room_time ON t_chat_message (room_id, create_time);
CREATE INDEX IF NOT EXISTS idx_msg_run ON t_chat_message (run_id);

-- ---------------------------------------------------------------------------
-- 能力中心：MCP / Skill
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_mcp_config
(
    id           varchar(64)   NOT NULL,
    user_id      varchar(64)   NOT NULL,
    name         varchar(128)  NOT NULL,
    description  varchar(512)  DEFAULT NULL,
    source_type  varchar(32)   NOT NULL DEFAULT 'json',
    source_path  varchar(1024) DEFAULT NULL,
    config_json  jsonb         DEFAULT NULL,
    server_count integer       NOT NULL DEFAULT 0,
    enabled      smallint      NOT NULL DEFAULT 1,
    create_time  timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time  timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted      integer       NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_mcp_config_user_deleted ON t_mcp_config (user_id, deleted);
CREATE INDEX IF NOT EXISTS idx_mcp_config_user_name_deleted ON t_mcp_config (user_id, name, deleted);

CREATE TABLE IF NOT EXISTS t_skill_package
(
    id               varchar(64)   NOT NULL,
    user_id          varchar(64)   NOT NULL,
    name             varchar(128)  NOT NULL,
    description      varchar(512)  DEFAULT NULL,
    package_path     varchar(1024) NOT NULL,
    entry_file       varchar(128)  NOT NULL DEFAULT 'SKILL.md',
    has_scripts      smallint      NOT NULL DEFAULT 0,
    has_references   smallint      NOT NULL DEFAULT 0,
    has_mcp          smallint      NOT NULL DEFAULT 0,
    mcp_config_json  jsonb         DEFAULT NULL,
    enabled          smallint      NOT NULL DEFAULT 1,
    create_time      timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted          integer       NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_skill_package_user_deleted ON t_skill_package (user_id, deleted);
CREATE INDEX IF NOT EXISTS idx_skill_package_user_name_deleted ON t_skill_package (user_id, name, deleted);

CREATE TABLE IF NOT EXISTS t_agent_skill
(
    id          varchar(64) NOT NULL,
    agent_id    varchar(64) NOT NULL,
    skill_id    varchar(64) NOT NULL,
    sort_order  integer     NOT NULL DEFAULT 0,
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_agent_skill_agent ON t_agent_skill (agent_id);
CREATE INDEX IF NOT EXISTS idx_agent_skill_skill ON t_agent_skill (skill_id);

CREATE TABLE IF NOT EXISTS t_agent_mcp_config
(
    id            varchar(64) NOT NULL,
    agent_id      varchar(64) NOT NULL,
    mcp_config_id varchar(64) NOT NULL,
    sort_order    integer     NOT NULL DEFAULT 0,
    create_time   timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_agent_mcp_agent ON t_agent_mcp_config (agent_id);
CREATE INDEX IF NOT EXISTS idx_agent_mcp_config ON t_agent_mcp_config (mcp_config_id);

-- ---------------------------------------------------------------------------
-- M1 App Studio: runs / run events / versions / preview state
-- (keep in sync with bootstrap/src/main/resources/sql/2026-12-24-app-studio.sql)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_run
(
    id                varchar(64)  NOT NULL,
    room_id           varchar(64)  NOT NULL,
    user_id           varchar(64)  NOT NULL,
    agent_id          varchar(64)  DEFAULT NULL,
    prompt            text         NOT NULL,
    conversation_id   varchar(64)  DEFAULT NULL,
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
    capabilities      jsonb        DEFAULT NULL,
    attachments       jsonb        DEFAULT NULL,
    draft_run_id      varchar(64)  DEFAULT NULL,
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

CREATE TABLE IF NOT EXISTS t_app_template
(
    id                varchar(64)   NOT NULL,
    user_id           varchar(64)   NOT NULL,
    name              varchar(128)  NOT NULL,
    source_app_id     varchar(64)   DEFAULT NULL,
    source_app_name   varchar(128)  DEFAULT NULL,
    source_version_id varchar(64)   DEFAULT NULL,
    source_version_no integer       DEFAULT NULL,
    snapshot_path     varchar(1024) NOT NULL,
    tree_hash         varchar(128)  NOT NULL,
    file_count        integer       NOT NULL DEFAULT 0,
    size_bytes        bigint        NOT NULL DEFAULT 0,
    thumbnail_path    varchar(1024) DEFAULT NULL,
    create_time       timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time       timestamp     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_app_template_user ON t_app_template (user_id, create_time DESC);

CREATE TABLE IF NOT EXISTS t_app_template_preview
(
    template_id      varchar(64)  NOT NULL,
    provider         varchar(32)  NOT NULL DEFAULT 'docker',
    container_name   varchar(128) DEFAULT NULL,
    container_id     varchar(128) DEFAULT NULL,
    host_port        integer      DEFAULT NULL,
    preview_url      varchar(512) DEFAULT NULL,
    status           varchar(24)  NOT NULL DEFAULT 'STOPPED',
    tree_hash        varchar(128) DEFAULT NULL,
    dependency_hash  varchar(128) DEFAULT NULL,
    last_error       text         DEFAULT NULL,
    error_code       varchar(32)  DEFAULT NULL,
    last_active_time timestamp    DEFAULT NULL,
    create_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time      timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (template_id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_template_preview_port
    ON t_app_template_preview (host_port) WHERE host_port IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_app_template_preview_active
    ON t_app_template_preview (status, last_active_time);

-- ---------------------------------------------------------------------------
-- App build conversations (keep in sync with
-- bootstrap/src/main/resources/sql/2026-12-26-app-conversation.sql)
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_conversation
(
    id             varchar(64)  NOT NULL,
    room_id        varchar(64)  NOT NULL,
    user_id        varchar(64)  NOT NULL,
    seq_no         integer      NOT NULL,
    skill_ids      jsonb        DEFAULT NULL,
    mcp_config_ids jsonb        DEFAULT NULL,
    create_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time    timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_conversation_seq ON t_app_conversation (room_id, seq_no);
CREATE INDEX IF NOT EXISTS idx_app_conversation_room ON t_app_conversation (room_id, seq_no);

-- ---------------------------------------------------------------------------
-- App composer image attachments (keep in sync with
-- bootstrap/src/main/resources/sql/2026-12-26-app-composer.sql)
-- Image files live under {workspace}/{userId}/{appId}/attachments and are never
-- part of output / version snapshots / the file tree.
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_app_attachment
(
    id              varchar(64)  NOT NULL,
    room_id         varchar(64)  NOT NULL,
    user_id         varchar(64)  NOT NULL,
    conversation_id varchar(64)  DEFAULT NULL,
    file_name       varchar(255) NOT NULL,
    mime_type       varchar(64)  NOT NULL,
    size_bytes      bigint       NOT NULL DEFAULT 0,
    storage_name    varchar(255) NOT NULL,
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_app_attachment_room ON t_app_attachment (room_id, create_time);

-- ---------------------------------------------------------------------------
-- update_time 触发器
-- ---------------------------------------------------------------------------
DROP TRIGGER IF EXISTS trg_t_user_update_time ON t_user;
CREATE TRIGGER trg_t_user_update_time
    BEFORE UPDATE ON t_user
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

DROP TRIGGER IF EXISTS trg_t_model_config_update_time ON t_model_config;
CREATE TRIGGER trg_t_model_config_update_time
    BEFORE UPDATE ON t_model_config
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

DROP TRIGGER IF EXISTS trg_t_agent_update_time ON t_agent;
CREATE TRIGGER trg_t_agent_update_time
    BEFORE UPDATE ON t_agent
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

DROP TRIGGER IF EXISTS trg_t_chat_room_update_time ON t_chat_room;
CREATE TRIGGER trg_t_chat_room_update_time
    BEFORE UPDATE ON t_chat_room
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

DROP TRIGGER IF EXISTS trg_t_mcp_config_update_time ON t_mcp_config;
CREATE TRIGGER trg_t_mcp_config_update_time
    BEFORE UPDATE ON t_mcp_config
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

DROP TRIGGER IF EXISTS trg_t_skill_package_update_time ON t_skill_package;
CREATE TRIGGER trg_t_skill_package_update_time
    BEFORE UPDATE ON t_skill_package
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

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

DROP TRIGGER IF EXISTS trg_t_app_template_preview_update_time ON t_app_template_preview;
CREATE TRIGGER trg_t_app_template_preview_update_time
    BEFORE UPDATE ON t_app_template_preview
    FOR EACH ROW EXECUTE FUNCTION set_update_time();

-- ---------------------------------------------------------------------------
-- 初始管理员账号
-- ---------------------------------------------------------------------------
INSERT INTO t_user (id, username, password, avatar, role, create_time, update_time, deleted)
SELECT '1',
       'admin',
       'admin',
       'https://avatars.githubusercontent.com/u/583231?v=4',
       'admin',
       CURRENT_TIMESTAMP,
       CURRENT_TIMESTAMP,
       0
WHERE NOT EXISTS (SELECT 1 FROM t_user WHERE username = 'admin' AND deleted = 0);
