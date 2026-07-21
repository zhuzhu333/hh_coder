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
