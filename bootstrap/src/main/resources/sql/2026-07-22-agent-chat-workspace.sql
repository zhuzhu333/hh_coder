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
