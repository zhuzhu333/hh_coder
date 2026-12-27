-- ============================================================================
-- App template migration (PostgreSQL, idempotent)
-- App templates let users save an application's active version (with a
-- homepage screenshot used as the card background) and reuse the project
-- when creating a new application.
-- Safe to run repeatedly (also executed automatically at backend startup).
-- ============================================================================

-- Display name of the template the app was created from. Built-in starter
-- templates keep this NULL and fall back to app_template.
ALTER TABLE t_chat_room ADD COLUMN IF NOT EXISTS app_template_name varchar(128);

-- ---------------------------------------------------------------------------
-- t_app_template: immutable, user-owned application project templates
-- snapshot_path is relative to the app snapshot root, thumbnail_path is
-- relative to the app template root ({workspace}/_app_templates).
-- ---------------------------------------------------------------------------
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
