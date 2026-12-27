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
    create_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time     timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted         integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_agent_user_deleted ON t_agent (user_id, deleted);
CREATE INDEX IF NOT EXISTS idx_agent_model_config ON t_agent (model_config_id);

-- ---------------------------------------------------------------------------
-- 聊天室 / 聊天消息
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS t_chat_room
(
    id          varchar(64)  NOT NULL,
    owner_id    varchar(64)  NOT NULL,
    title       varchar(128) NOT NULL,
    agent_ids   jsonb        DEFAULT NULL,
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    deleted     integer      NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_room_owner ON t_chat_room (owner_id, deleted);
CREATE INDEX IF NOT EXISTS idx_room_update_time ON t_chat_room (update_time);

CREATE TABLE IF NOT EXISTS t_chat_message
(
    id          varchar(64) NOT NULL,
    room_id     varchar(64) NOT NULL,
    sender_type varchar(16) NOT NULL,
    sender_id   varchar(64) NOT NULL,
    content     text        DEFAULT NULL,
    tool_events jsonb       DEFAULT NULL,
    create_time timestamp   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE INDEX IF NOT EXISTS idx_msg_room_time ON t_chat_message (room_id, create_time);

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
