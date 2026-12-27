-- ============================================================================
-- App composer capabilities & image attachments migration (PostgreSQL, idempotent)
-- Conversations remember mounted Skill/MCP ids; runs and user messages snapshot the
-- mounted capabilities and uploaded image attachment descriptors; image files live in
-- {workspace}/{userId}/{appId}/attachments (outside output, never snapshotted).
-- Safe to run repeatedly (also executed automatically at backend startup).
-- ============================================================================

ALTER TABLE t_app_conversation ADD COLUMN IF NOT EXISTS skill_ids jsonb DEFAULT NULL;
ALTER TABLE t_app_conversation ADD COLUMN IF NOT EXISTS mcp_config_ids jsonb DEFAULT NULL;
ALTER TABLE t_chat_message ADD COLUMN IF NOT EXISTS capabilities jsonb DEFAULT NULL;
ALTER TABLE t_chat_message ADD COLUMN IF NOT EXISTS attachments jsonb DEFAULT NULL;
ALTER TABLE t_app_run ADD COLUMN IF NOT EXISTS capabilities jsonb DEFAULT NULL;
ALTER TABLE t_app_run ADD COLUMN IF NOT EXISTS attachments jsonb DEFAULT NULL;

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
