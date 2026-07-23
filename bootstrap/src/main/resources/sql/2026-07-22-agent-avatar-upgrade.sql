USE `hh_coder`;

ALTER TABLE `t_agent`
    ADD COLUMN `avatar_url` varchar(512) DEFAULT NULL COMMENT 'Agent avatar URL' AFTER `description`;
