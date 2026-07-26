ALTER TABLE `t_model_config`
    ADD COLUMN `enabled` tinyint NOT NULL DEFAULT 0 COMMENT 'User default enabled model' AFTER `model_name`;

CREATE TABLE IF NOT EXISTS `t_mcp_config`
(
    `id`           varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`      varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`         varchar(128) NOT NULL COMMENT 'MCP config name',
    `description`  varchar(512)          DEFAULT NULL COMMENT 'Description',
    `source_type`  varchar(32)  NOT NULL DEFAULT 'json' COMMENT 'json/folder',
    `source_path`  varchar(1024)         DEFAULT NULL COMMENT 'Relative source folder path',
    `config_json`  json                  DEFAULT NULL COMMENT 'Harness ToolsConfig JSON',
    `server_count` int          NOT NULL DEFAULT 0 COMMENT 'MCP server count',
    `enabled`      tinyint      NOT NULL DEFAULT 1 COMMENT 'Enabled flag',
    `create_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`  datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`      int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_mcp_config_user_deleted` (`user_id`, `deleted`),
    KEY `idx_mcp_config_user_name_deleted` (`user_id`, `name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'MCP configuration';

CREATE TABLE IF NOT EXISTS `t_skill_package`
(
    `id`              varchar(64)  NOT NULL COMMENT 'Primary key',
    `user_id`         varchar(64)  NOT NULL COMMENT 'Owner user id',
    `name`            varchar(128) NOT NULL COMMENT 'Skill name',
    `description`     varchar(512)          DEFAULT NULL COMMENT 'Description',
    `package_path`    varchar(1024) NOT NULL COMMENT 'Relative skill package path',
    `entry_file`      varchar(128) NOT NULL DEFAULT 'SKILL.md' COMMENT 'Entry file',
    `has_scripts`     tinyint      NOT NULL DEFAULT 0 COMMENT 'Has scripts directory',
    `has_references`  tinyint      NOT NULL DEFAULT 0 COMMENT 'Has references directory',
    `has_mcp`         tinyint      NOT NULL DEFAULT 0 COMMENT 'Has skill MCP config',
    `mcp_config_json` json                  DEFAULT NULL COMMENT 'Skill-owned MCP ToolsConfig JSON',
    `enabled`         tinyint      NOT NULL DEFAULT 1 COMMENT 'Enabled flag',
    `create_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    `update_time`     datetime     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT 'Update time',
    `deleted`         int          NOT NULL DEFAULT 0 COMMENT 'Logical delete flag',
    PRIMARY KEY (`id`),
    KEY `idx_skill_package_user_deleted` (`user_id`, `deleted`),
    KEY `idx_skill_package_user_name_deleted` (`user_id`, `name`, `deleted`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Skill package';

CREATE TABLE IF NOT EXISTS `t_agent_skill`
(
    `id`          varchar(64) NOT NULL COMMENT 'Primary key',
    `agent_id`    varchar(64) NOT NULL COMMENT 'Agent id',
    `skill_id`    varchar(64) NOT NULL COMMENT 'Skill package id',
    `sort_order`  int         NOT NULL DEFAULT 0 COMMENT 'Sort order',
    `create_time` datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_agent_skill_agent` (`agent_id`),
    KEY `idx_agent_skill_skill` (`skill_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Agent skill binding';

CREATE TABLE IF NOT EXISTS `t_agent_mcp_config`
(
    `id`            varchar(64) NOT NULL COMMENT 'Primary key',
    `agent_id`      varchar(64) NOT NULL COMMENT 'Agent id',
    `mcp_config_id` varchar(64) NOT NULL COMMENT 'MCP config id',
    `sort_order`    int         NOT NULL DEFAULT 0 COMMENT 'Sort order',
    `create_time`   datetime    NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Create time',
    PRIMARY KEY (`id`),
    KEY `idx_agent_mcp_agent` (`agent_id`),
    KEY `idx_agent_mcp_config` (`mcp_config_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci COMMENT = 'Agent MCP binding';
