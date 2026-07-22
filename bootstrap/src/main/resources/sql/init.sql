CREATE DATABASE IF NOT EXISTS `hh_coder`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_unicode_ci;

USE `hh_coder`;

CREATE TABLE IF NOT EXISTS `t_user`
(
    `id`          varchar(64)  NOT NULL COMMENT 'Primary key',
    `username`    varchar(64)  NOT NULL COMMENT 'Username',
    `password`    varchar(128) NOT NULL COMMENT 'Password',
    `avatar`      varchar(512)          DEFAULT NULL COMMENT 'Avatar URL',
    `role`        varchar(32)  NOT NULL DEFAULT 'user' COMMENT 'Role: admin/user',
    `create_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`     int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_t_user_username_deleted` (`username`, `deleted`),
    KEY `idx_t_user_update_time` (`update_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'User';

CREATE TABLE IF NOT EXISTS `t_model_config`
(
    `id`           varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`      varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`         varchar(64)  NOT NULL COMMENT 'Config name',
    `provider`     varchar(32)  NOT NULL DEFAULT 'openai' COMMENT 'Model provider',
    `api_key`      varchar(512) NOT NULL COMMENT 'API key',
    `endpoint_url` varchar(512) NOT NULL COMMENT 'Endpoint URL',
    `model_name`   varchar(128)          DEFAULT NULL COMMENT 'Model name',
    `create_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`      int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_t_model_config_user_deleted` (`user_id`, `deleted`),
    KEY `idx_t_model_config_user_name_deleted` (`user_id`, `name`, `deleted`),
    KEY `idx_t_model_config_update_time` (`update_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Model configuration';

INSERT INTO `t_user` (`id`, `username`, `password`, `avatar`, `role`, `create_time`, `update_time`, `deleted`)
SELECT '1',
       'admin',
       'admin',
       'https://avatars.githubusercontent.com/u/583231?v=4',
       'admin',
       NOW(),
       NOW(),
       0
WHERE NOT EXISTS (SELECT 1 FROM `t_user` WHERE `username` = 'admin' AND `deleted` = 0);

CREATE TABLE IF NOT EXISTS `t_agent`
(
    `id`              varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`         varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`            varchar(64)  NOT NULL COMMENT 'Agent name',
    `description`     varchar(512)          DEFAULT NULL COMMENT 'Agent description',
    `sys_prompt`      text                  DEFAULT NULL COMMENT 'System prompt',
    `model_config_id` varchar(64)  NOT NULL COMMENT 'Model config id',
    `skill_path`      varchar(512)          DEFAULT NULL COMMENT 'Relative skill path',
    `mcp_config`      json                  DEFAULT NULL COMMENT 'MCP server config',
    `create_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`         int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_agent_user_deleted` (`user_id`, `deleted`),
    KEY `idx_agent_model_config` (`model_config_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'AI agent';

CREATE TABLE IF NOT EXISTS `t_chat_room`
(
    `id`          varchar(64)  NOT NULL COMMENT 'Primary key',
    `owner_id`    varchar(64)  NOT NULL COMMENT 'Owner user id',
    `title`       varchar(128) NOT NULL COMMENT 'Chat room title',
    `agent_ids`   json                  DEFAULT NULL COMMENT 'Invited agent ids',
    `create_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time` datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`     int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_room_owner` (`owner_id`, `deleted`),
    KEY `idx_room_update_time` (`update_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Chat room';

CREATE TABLE IF NOT EXISTS `t_chat_message`
(
    `id`          varchar(64) NOT NULL COMMENT 'Primary key',
    `room_id`     varchar(64) NOT NULL COMMENT 'Chat room id',
    `sender_type` varchar(16) NOT NULL COMMENT 'USER / AGENT / SYSTEM',
    `sender_id`   varchar(64) NOT NULL COMMENT 'User id or agent id',
    `content`     text                 DEFAULT NULL COMMENT 'Markdown content',
    `tool_events` json                 DEFAULT NULL COMMENT 'Tool events',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_msg_room_time` (`room_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_unicode_ci
  COMMENT = 'Chat message';
