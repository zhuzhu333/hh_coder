-- ============================================================================
-- App template preview migration (PostgreSQL, idempotent)
-- One preview row per app template: the template preview container shares one
-- running dev server across clients, keeps a stable host port and tracks the
-- workspace tree hash / dependency hash used to decide rebuilds.
-- Safe to run repeatedly (also executed automatically at backend startup).
-- ============================================================================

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

-- 同表端口唯一（nullable 列在 PG 中多个 NULL 不冲突）；跨表唯一由应用层全局锁保证
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_template_preview_port
    ON t_app_template_preview (host_port) WHERE host_port IS NOT NULL;
-- 容量/LRU/空闲回收按状态与活跃时间扫描
CREATE INDEX IF NOT EXISTS idx_app_template_preview_active
    ON t_app_template_preview (status, last_active_time);

-- 与 t_app_preview 一致，复用 set_update_time()；CREATE OR REPLACE 保证独立执行也幂等
CREATE OR REPLACE FUNCTION set_update_time() RETURNS trigger AS $$
BEGIN
    NEW.update_time = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_t_app_template_preview_update_time ON t_app_template_preview;
CREATE TRIGGER trg_t_app_template_preview_update_time
    BEFORE UPDATE ON t_app_template_preview
    FOR EACH ROW EXECUTE FUNCTION set_update_time();
