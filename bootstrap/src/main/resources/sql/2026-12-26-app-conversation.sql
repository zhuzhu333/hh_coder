-- ============================================================================
-- App build conversation migration (PostgreSQL, idempotent)
-- Each APP room owns one or more build conversations (default session id = appId,
-- new sessions "{appId}-c{seqNo}"). Runs, messages and the room pointer carry the
-- conversation id so a new conversation starts a brand-new Agent session.
-- Safe to run repeatedly (also executed automatically at backend startup).
-- ============================================================================

ALTER TABLE t_chat_room ADD COLUMN IF NOT EXISTS current_conversation_id varchar(64);
ALTER TABLE t_chat_message ADD COLUMN IF NOT EXISTS conversation_id varchar(64);
ALTER TABLE t_app_run ADD COLUMN IF NOT EXISTS conversation_id varchar(64);

CREATE TABLE IF NOT EXISTS t_app_conversation
(
    id          varchar(64)  NOT NULL,
    room_id     varchar(64)  NOT NULL,
    user_id     varchar(64)  NOT NULL,
    seq_no      integer      NOT NULL,
    create_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time timestamp    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_app_conversation_seq ON t_app_conversation (room_id, seq_no);
CREATE INDEX IF NOT EXISTS idx_app_conversation_room ON t_app_conversation (room_id, seq_no);

-- Backfill (idempotent): default conversation row per APP room, room pointer,
-- legacy messages and runs all belong to the default conversation (id = room.id).
INSERT INTO t_app_conversation (id, room_id, user_id, seq_no, create_time, update_time)
SELECT r.id, r.id, r.owner_id, 0, COALESCE(r.create_time, CURRENT_TIMESTAMP), COALESCE(r.update_time, CURRENT_TIMESTAMP)
FROM t_chat_room r
WHERE r.room_type = 'APP'
ON CONFLICT (id) DO NOTHING;

UPDATE t_chat_room SET current_conversation_id = id
WHERE room_type = 'APP' AND current_conversation_id IS NULL;

UPDATE t_chat_message m SET conversation_id = m.room_id
FROM t_chat_room r
WHERE r.id = m.room_id AND r.room_type = 'APP' AND m.conversation_id IS NULL;

UPDATE t_app_run SET conversation_id = room_id WHERE conversation_id IS NULL;
