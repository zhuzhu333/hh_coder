ALTER TABLE t_model_config
    ADD COLUMN IF NOT EXISTS enabled smallint NOT NULL DEFAULT 0;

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
